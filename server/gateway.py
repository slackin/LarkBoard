#!/usr/bin/env python3
"""LarkBoard Cloud: the hosted cleanup engine's gateway.

Apache (on the home router) terminates TLS for the public name and proxies /v1/ here. This turns a
cleanup request (a style, the dictated text and the user's dictionary words) into a chat request for
the model set in /etc/conf.d/larkboard-cloud (Gemma 4 E4B, 32k context) on Ollama, and returns the cleaned text.

It exists so the model itself is never exposed: only these cleanup requests get through, always on
one model and context size (another tag would make Ollama reload and slow down its other users), with
the text size, output length, request rate per address and concurrency all capped.

It also takes in-app feedback (/v1/feedback) and serves the admin pages: feedback review (/admin/, feedback.py) and
usage and health (/admin/stats/, stats.py). Apache only lets the home network and WireGuard reach those.

Privacy: the dictated text is never logged or stored. The log has one line per request: time, style,
sizes, duration and result. Standard library only.
"""
import collections
import http.client
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import feedback  # noqa: E402  (in-app feedback queue and its review page)
import stats  # noqa: E402  (usage and health, and their page)
LISTEN = os.environ.get("LARK_LISTEN", "127.0.0.1:8795")
OLLAMA = os.environ.get("LARK_OLLAMA", "http://10.42.1.53:11434")
# A second server with the same model, asked only while the main one is busy or down. Empty: none.
SPARE = os.environ.get("LARK_OLLAMA_SPARE", "").strip()
MODEL = os.environ.get("LARK_MODEL", "gemma4:e4b-32k")
# How long Ollama keeps the model loaded after each request: "-1" (forever), "30m", or unset for the
# server's default. Sent with every request, since each one resets the model's timer.
_ka = os.environ.get("LARK_KEEP_ALIVE", "").strip()
KEEP_ALIVE = (int(_ka) if _ka.lstrip("-").isdigit() else _ka) if _ka else None

MAX_TEXT = 4000          # characters of dictation per request
MAX_VOCAB_WORDS = 300
MAX_VOCAB_CHARS = 4000
MAX_BODY = 64 * 1024
# Requests at Ollama at once. The rest wait in line, first come first served, for at most QUEUE_WAIT seconds;
# with QUEUE_MAX already waiting, one more is turned away at once. The app then puts the words in as heard.
# One each: Ollama works on one at a time (unless OLLAMA_NUM_PARALLEL says otherwise there), so a second would only wait
# inside it instead of going to the spare.
CONCURRENT = int(os.environ.get("LARK_CONCURRENT") or 1)
SPARE_CONCURRENT = int(os.environ.get("LARK_SPARE_CONCURRENT") or 1)
QUEUE_WAIT = float(os.environ.get("LARK_QUEUE_WAIT") or 6)
QUEUE_MAX = int(os.environ.get("LARK_QUEUE_MAX") or 20)
OLLAMA_TIMEOUT = float(os.environ.get("LARK_OLLAMA_TIMEOUT") or 20)  # then the other server gets it
CONNECT_TIMEOUT = 1.5
WATCH_EVERY = float(os.environ.get("LARK_WATCH_EVERY") or 5)
PER_MINUTE = 30          # per client address (token bucket)
PER_DAY = 500


def load_prompts():
    """prompts.json is exported from the app (CloudPromptExport) on deploy. Each style's examples
    become chat turns: mid-size models follow them far better there than inside the system prompt."""
    with open(os.path.join(HERE, "prompts.json"), encoding="utf-8") as f:
        raw = json.load(f)
    styles = {}
    for name, system in raw.items():
        turns = []
        m = re.search(r"\n(Examples?):\n(.*?)\n\n", system, re.S)
        if m:
            lines = [l for l in m.group(2).strip().split("\n") if l.strip()]
            for i in range(0, len(lines) - 1, 2):
                q, a = lines[i].strip(), lines[i + 1].strip()
                if q.startswith("<text>") and q.endswith("</text>"):
                    turns += [{"role": "user", "content": "<text>\n" + q[6:-7] + "\n</text>"},
                              {"role": "assistant", "content": a}]
            if turns:
                system = system.replace(m.group(0), "\n\n")
        styles[name] = (system, turns)
    return styles


STYLES = load_prompts()


def wrap(text, vocabulary):
    """The user message, as the app's CleanupPrompt.wrap builds it."""
    vocab = ""
    if vocabulary:
        vocab = ("<vocabulary>\nThe user's own words. When the text contains one of these, or something that "
                 "sounds like one, spell it exactly as written here:\n" + ", ".join(vocabulary) + "\n</vocabulary>\n\n")
    return vocab + "<text>\n" + text + "\n</text>"


class Limiter:
    """Per-address token bucket plus a daily count. In memory: a restart forgives everyone."""

    def __init__(self):
        self.lock = threading.Lock()
        self.buckets = {}  # addr -> [tokens, last, day, count]

    def allow(self, addr):
        now = time.time()
        day = int(now // 86400)
        with self.lock:
            if len(self.buckets) > 50000:
                self.buckets.clear()
            b = self.buckets.setdefault(addr, [PER_MINUTE, now, day, 0])
            b[0] = min(PER_MINUTE, b[0] + (now - b[1]) * PER_MINUTE / 60.0)
            b[1] = now
            if b[2] != day:
                b[2], b[3] = day, 0
            if b[0] < 1 or b[3] >= PER_DAY:
                return False
            b[0] -= 1
            b[3] += 1
            return True


class Host:
    """An Ollama server: the main one, or the spare that helps out when the main one is busy or down."""

    def __init__(self, name, url, places):
        self.name, self.url, self.free, self.places = name, url.rstrip("/"), places, places
        self.ping, self.model, self.since = None, None, None  # for the admin page: ms to answer, what's loaded, when it last came or went
        self.ready = True  # answers, with the model loaded; kept up to date by watch()

    def call(self, path, body=None, timeout=5.0):
        """A dead machine is given up on in CONNECT_TIMEOUT, however long the answer itself may take."""
        u = urllib.parse.urlsplit(self.url)
        c = http.client.HTTPConnection(u.hostname, u.port or 80, timeout=CONNECT_TIMEOUT)
        try:
            c.connect()
            c.sock.settimeout(timeout)
            c.request("POST" if body else "GET", path, json.dumps(body).encode() if body else None, {"Content-Type": "application/json"})
            r = c.getresponse()
            data = r.read()
            if r.status != 200:
                raise OSError(f"HTTP {r.status}")
            return json.loads(data)
        except http.client.HTTPException as e:
            raise OSError(type(e).__name__)
        finally:
            c.close()


class Line:
    """The places at the Ollama servers, and the line for them: strictly first come, first served. A request gets the
    main server when that has a place, else the spare."""

    def __init__(self, hosts, longest):
        self.lock = threading.Lock()
        self.hosts = hosts
        self.longest = longest
        self.waiting = collections.deque()  # [Event, hosts it won't take, the host it got]

    def _fit(self, but):
        """The servers for one that won't take those in [but]: the ready ones. If none is, the main one is worth a try."""
        return [h for h in self.hosts if h.ready and h not in but] or [h for h in self.hosts[:1] if h not in but]

    def _pick(self, but):
        return next((h for h in self._fit(but) if h.free > 0), None)

    def _serve(self):
        """Gives free places to those in line, in order."""
        for w in list(self.waiting):
            h = self._pick(w[1])
            if h:
                h.free -= 1
                w[2] = h
                self.waiting.remove(w)
                w[0].set()

    def enter(self, wait, but=(), first=False):
        """(the host it got or None, how many were ahead in line). Leave that host when done. [first]: to the front of the
        line, for one whose server just failed it."""
        with self.lock:
            ahead = 0 if first else len(self.waiting)
            if not ahead:
                h = self._pick(but)
                if h:
                    h.free -= 1
                    return h, 0
            if wait <= 0 or ahead >= self.longest or not self._fit(but):
                return None, ahead
            w = [threading.Event(), but, None]
            self.waiting.appendleft(w) if first else self.waiting.append(w)
        if not w[0].wait(wait):
            with self.lock:
                if not w[2]:  # else its turn came just as it gave up
                    self.waiting.remove(w)
        return w[2], ahead

    def leave(self, host):
        with self.lock:
            host.free += 1
            self._serve()

    def mark(self, host, ready):
        with self.lock:
            changed, host.ready = host.ready != ready, ready
            if changed or host.since is None:
                host.since = int(time.time())
            self._serve()
        if changed:
            log(host=host.name, ready=ready)


def watch(host):
    """Keeps [Host.ready] true to life, so nobody has to find out for themselves that a server is down. One that is up
    without the model (just restarted) is told to load it, and isn't used until it has."""
    while True:
        try:
            asked = time.time()
            models = host.call("/api/ps").get("models") or []
            host.ping = round((time.time() - asked) * 1000)
            loaded = any(m.get("name") == MODEL for m in models)
            host.model = MODEL if loaded else None
            line.mark(host, loaded)
            if not loaded:
                host.call("/api/generate", {"model": MODEL, "keep_alive": -1 if KEEP_ALIVE is None else KEEP_ALIVE}, timeout=180)
                continue
        except (OSError, ValueError):
            host.ping = host.model = None
            line.mark(host, False)
        time.sleep(WATCH_EVERY)


limiter = Limiter()
warm_limiter = Limiter()
HOSTS = [Host("main", OLLAMA, CONCURRENT)] + ([Host("spare", SPARE, SPARE_CONCURRENT)] if SPARE else [])
line = Line(HOSTS, QUEUE_MAX)


def warm(styles):
    """Has the model read these styles' instructions and examples, so a cleanup soon after only has
    the dictation left to read. The app asks when the mic is tapped; no text is involved."""
    # Only the main server: the spare is for cleanups.
    host, _ = line.enter(0, but=HOSTS[1:])
    if not host:
        return  # busy with real work
    started = time.time()
    try:
        for style in styles:
            system, turns = STYLES[style]
            body = {"model": MODEL, "stream": False, "think": False, "options": {"temperature": 0, "num_predict": 1},
                    "messages": [{"role": "system", "content": system}] + turns + [{"role": "user", "content": "<text>\n"}]}
            if KEEP_ALIVE is not None:
                body["keep_alive"] = KEEP_ALIVE
            host.call("/api/chat", body, OLLAMA_TIMEOUT)
        log(warm="+".join(styles), ms=int((time.time() - started) * 1000), result="ok")
    except (OSError, ValueError) as e:
        log(warm="+".join(styles), result=type(e).__name__)
    finally:
        line.leave(host)


def log(**fields):
    print(time.strftime("%Y-%m-%dT%H:%M:%S ") + " ".join(f"{k}={v}" for k, v in fields.items()), flush=True)
    stats.record(fields)


class Handler(BaseHTTPRequestHandler):
    server_version = "LarkBoardCloud/1"
    sys_version = ""

    def log_message(self, *args):  # the default logs every request line; we log our own, without text
        pass

    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def client(self):
        # Apache appends the caller to X-Forwarded-For; only its last entry can be trusted.
        fwd = self.headers.get("X-Forwarded-For", "")
        return fwd.split(",")[-1].strip() or self.client_address[0]

    def reply_html(self, code, page):
        data = page.encode()
        self.send_response(code)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Frame-Options", "DENY")
        self.end_headers()
        self.wfile.write(data)

    def redirect(self, url):
        self.send_response(303)
        self.send_header("Location", url)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def read_json(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return None
        if length <= 0 or length > MAX_BODY:
            return None
        try:
            return json.loads(self.rfile.read(length))
        except Exception:
            return None

    def do_GET(self):
        if self.path == "/v1/health":
            return self.reply(200, {"ok": True, "styles": sorted(STYLES)})
        url = urllib.parse.urlsplit(self.path)
        if url.path == "/admin/":
            notice = urllib.parse.parse_qs(url.query).get("n", [""])[0]
            return self.reply_html(200, feedback.page(notice))
        if url.path == "/admin/stats/":
            return self.reply_html(200, stats.page())
        if url.path == "/admin/stats.json":
            range_ = urllib.parse.parse_qs(url.query).get("range", [""])[0]
            return self.reply(200, stats.report(range_, HOSTS, line, feedback.waiting()))
        self.reply(404, {"error": "not_found"})

    def do_POST(self):
        if self.path == "/v1/feedback":
            req = self.read_json()
            if not isinstance(req, dict):
                return self.reply(400, {"error": "bad_request"})
            if not feedback.allow(self.client()):
                log(feedback=req.get("kind"), result="rate_limited")
                return self.reply(429, {"error": "rate_limited"})
            code, body = feedback.submit(req)
            log(feedback=req.get("kind"), chars=len(str(req.get("message") or "")), result="ok" if code == 200 else body.get("error"))
            return self.reply(code, body)
        if self.path == "/v1/warm":
            req = self.read_json()
            styles = req.get("styles") if isinstance(req, dict) else None
            if not isinstance(styles, list) or not 1 <= len(styles) <= 2 or any(not isinstance(s, str) or s not in STYLES for s in styles):
                return self.reply(400, {"error": "bad_request"})
            if warm_limiter.allow(self.client()):
                threading.Thread(target=warm, args=(styles,), daemon=True).start()
            return self.reply(202, {"ok": True})
        m = re.fullmatch(r"/admin/(approve|reject|delete)/(\d+)", self.path)
        if m:
            if not feedback.same_origin(self.headers):
                return self.reply(403, {"error": "forbidden"})
            url, notice = getattr(feedback, m.group(1))(int(m.group(2)))
            log(admin=m.group(1), id=m.group(2))
            return self.redirect(url if url != "/admin/" else "/admin/?" + urllib.parse.urlencode({"n": notice}))
        if self.path != "/v1/cleanup":
            return self.reply(404, {"error": "not_found"})
        started = time.time()
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = -1
        if length <= 0 or length > MAX_BODY:
            return self.reply(413, {"error": "too_large"})
        try:
            req = json.loads(self.rfile.read(length))
            style = req["style"]
            text = req["text"]
            vocabulary = req.get("vocabulary") or []
            assert isinstance(style, str) and isinstance(text, str) and isinstance(vocabulary, list)
            assert all(isinstance(w, str) for w in vocabulary)
        except Exception:
            return self.reply(400, {"error": "bad_request"})
        text = text.strip()
        vocabulary = [w.strip() for w in vocabulary if w.strip()][:MAX_VOCAB_WORDS]
        if style not in STYLES:
            return self.reply(400, {"error": "unknown_style"})
        if not text or len(text) > MAX_TEXT or sum(len(w) for w in vocabulary) > MAX_VOCAB_CHARS:
            return self.reply(413, {"error": "too_large"})
        app = stats.app_version(self.headers.get("User-Agent"))
        app = {"app": app} if app else {}
        if not limiter.allow(self.client()):
            log(style=style, chars=len(text), **app, result="rate_limited")
            return self.reply(429, {"error": "rate_limited"})
        joined = time.time()
        host, ahead = line.enter(QUEUE_WAIT)
        # In every line below: "wait" is the time in line, "ahead" how many were in line before it, "ms" everything.
        queued = {"wait": int((time.time() - joined) * 1000), "ahead": ahead}
        if not host:
            log(style=style, chars=len(text), **queued, **app, result="busy")
            return self.reply(503, {"error": "busy"})
        system, turns = STYLES[style]
        body = {
            "model": MODEL,
            "stream": False,
            # Reasoning models would think for many seconds first; a keyboard can't wait for that.
            # Ollama ignores this for models that don't think.
            "think": False,
            "messages": [{"role": "system", "content": system}] + turns +
                        [{"role": "user", "content": wrap(text, vocabulary)}],
            # Output is about as long as the input (dialects up to half again): ~4 characters a token.
            "options": {"temperature": 0, "num_predict": min(1600, int(len(text) / 4 * 2) + 64)},
        }
        if KEEP_ALIVE is not None:
            body["keep_alive"] = KEEP_ALIVE
        out, failed = None, []
        while host:
            try:
                out = host.call("/api/chat", body, OLLAMA_TIMEOUT)["message"]["content"].strip()
                break
            except (OSError, KeyError, ValueError, TypeError) as e:
                failed.append(host)
                line.mark(host, False)
                log(style=style, chars=len(text), host=host.name, **queued, ms=int((time.time() - started) * 1000), result="upstream_" + type(e).__name__)
            finally:
                line.leave(host)
            # The other server gets it, if there is one that hasn't failed it too.
            host = line.enter(QUEUE_WAIT, but=failed, first=True)[0] if len(failed) < len(HOSTS) else None
        if out is None:
            log(style=style, chars=len(text), **queued, **app, ms=int((time.time() - started) * 1000), result="unavailable")
            return self.reply(502, {"error": "unavailable"})
        log(style=style, chars=len(text), out=len(out), host=host.name, **queued, **app, ms=int((time.time() - started) * 1000), result="ok" if out else "empty")
        if not out:
            return self.reply(502, {"error": "empty"})
        self.reply(200, {"text": out})


def main():
    host, port = LISTEN.rsplit(":", 1)
    srv = ThreadingHTTPServer((host, int(port)), Handler)
    srv.daemon_threads = True
    for h in HOSTS:
        threading.Thread(target=watch, args=(h,), daemon=True).start()
    log(listening=LISTEN, model=MODEL, spare=SPARE or None, keep_alive=KEEP_ALIVE, styles=len(STYLES),
        concurrent=CONCURRENT, queue_wait=QUEUE_WAIT, queue_max=QUEUE_MAX)
    stats.start(HOSTS)
    srv.serve_forever()


if __name__ == "__main__":
    sys.exit(main())
