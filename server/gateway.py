#!/usr/bin/env python3
"""LarkBoard Cloud: the hosted cleanup engine's gateway.

Apache (on the home router) terminates TLS for the public name and proxies /v1/ here. This turns a
cleanup request (a style, the dictated text and the user's dictionary words) into a chat request for
the model set in /etc/conf.d/larkboard-cloud (Gemma 4 E4B, 32k context) on Ollama, and returns the cleaned text.

It exists so the model itself is never exposed: only these cleanup requests get through, always on
one model and context size (another tag would make Ollama reload and slow down its other users), with
the text size, output length, request rate per address and concurrency all capped.

It also takes in-app feedback (/v1/feedback) and serves its review page (/admin/, which Apache only
lets the home network and WireGuard reach); see feedback.py.

Privacy: the dictated text is never logged or stored. The log has one line per request: time, style,
sizes, duration and result. Standard library only.
"""
import collections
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
LISTEN = os.environ.get("LARK_LISTEN", "127.0.0.1:8795")
OLLAMA = os.environ.get("LARK_OLLAMA", "http://10.42.1.53:11434")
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
CONCURRENT = int(os.environ.get("LARK_CONCURRENT") or 2)
QUEUE_WAIT = float(os.environ.get("LARK_QUEUE_WAIT") or 6)
QUEUE_MAX = int(os.environ.get("LARK_QUEUE_MAX") or 20)
OLLAMA_TIMEOUT = 60.0
PER_MINUTE = 15          # per client address (token bucket)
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


class Line:
    """The places at Ollama, and the line for them: strictly first come, first served."""

    def __init__(self, places, longest):
        self.lock = threading.Lock()
        self.free = places
        self.longest = longest
        self.waiting = collections.deque()  # an Event for each request in line, set when it gets a place

    def enter(self, wait):
        """(whether it got a place, how many were ahead in line). Leave when done, if it did."""
        with self.lock:
            ahead = len(self.waiting)
            if self.free > 0 and not ahead:
                self.free -= 1
                return True, 0
            if wait <= 0 or ahead >= self.longest:
                return False, ahead
            turn = threading.Event()
            self.waiting.append(turn)
        if turn.wait(wait):
            return True, ahead
        with self.lock:
            if turn.is_set():  # its turn came just as it gave up
                return True, ahead
            self.waiting.remove(turn)
            return False, ahead

    def leave(self):
        with self.lock:
            if self.waiting:
                self.waiting.popleft().set()  # the place goes straight to the next in line
            else:
                self.free += 1


limiter = Limiter()
warm_limiter = Limiter()
line = Line(CONCURRENT, QUEUE_MAX)


def warm(styles):
    """Has the model read these styles' instructions and examples, so a cleanup soon after only has
    the dictation left to read. The app asks when the mic is tapped; no text is involved."""
    if not line.enter(0)[0]:
        return  # busy with real work
    started = time.time()
    try:
        for style in styles:
            system, turns = STYLES[style]
            body = {"model": MODEL, "stream": False, "think": False, "options": {"temperature": 0, "num_predict": 1},
                    "messages": [{"role": "system", "content": system}] + turns + [{"role": "user", "content": "<text>\n"}]}
            if KEEP_ALIVE is not None:
                body["keep_alive"] = KEEP_ALIVE
            r = urllib.request.Request(OLLAMA + "/api/chat", json.dumps(body).encode(), {"Content-Type": "application/json"})
            urllib.request.urlopen(r, timeout=OLLAMA_TIMEOUT).read()
        log(warm="+".join(styles), ms=int((time.time() - started) * 1000), result="ok")
    except (OSError, ValueError) as e:
        log(warm="+".join(styles), result=type(e).__name__)
    finally:
        line.leave()


def log(**fields):
    print(time.strftime("%Y-%m-%dT%H:%M:%S ") + " ".join(f"{k}={v}" for k, v in fields.items()), flush=True)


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
        if not limiter.allow(self.client()):
            log(style=style, chars=len(text), result="rate_limited")
            return self.reply(429, {"error": "rate_limited"})
        joined = time.time()
        got, ahead = line.enter(QUEUE_WAIT)
        # In every line below: "wait" is the time in line, "ahead" how many were in line before it, "ms" everything.
        queued = {"wait": int((time.time() - joined) * 1000), "ahead": ahead}
        if not got:
            log(style=style, chars=len(text), **queued, result="busy")
            return self.reply(503, {"error": "busy"})
        try:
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
            r = urllib.request.Request(OLLAMA + "/api/chat", json.dumps(body).encode(),
                                       {"Content-Type": "application/json"})
            with urllib.request.urlopen(r, timeout=OLLAMA_TIMEOUT) as resp:
                out = json.load(resp)["message"]["content"].strip()
        except (urllib.error.URLError, TimeoutError, OSError, KeyError, ValueError) as e:
            log(style=style, chars=len(text), **queued, ms=int((time.time() - started) * 1000), result="upstream_" + type(e).__name__)
            return self.reply(502, {"error": "unavailable"})
        finally:
            line.leave()
        log(style=style, chars=len(text), out=len(out), **queued, ms=int((time.time() - started) * 1000), result="ok")
        if not out:
            return self.reply(502, {"error": "empty"})
        self.reply(200, {"text": out})


def main():
    host, port = LISTEN.rsplit(":", 1)
    srv = ThreadingHTTPServer((host, int(port)), Handler)
    srv.daemon_threads = True
    log(listening=LISTEN, model=MODEL, keep_alive=KEEP_ALIVE, styles=len(STYLES),
        concurrent=CONCURRENT, queue_wait=QUEUE_WAIT, queue_max=QUEUE_MAX)
    srv.serve_forever()


if __name__ == "__main__":
    sys.exit(main())
