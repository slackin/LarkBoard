#!/usr/bin/env python3
"""Tests the gateway against two pretend Ollama servers: the line, the overflow to the spare, and what happens when a
server is down, stuck or without the model. Nothing real is called. Usage: server/test_line.py"""
import collections, json, os, re, shutil, socket, subprocess, sys, tempfile, threading, time, urllib.error, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
dir = tempfile.mkdtemp()
for f in ("gateway.py", "feedback.py", "stats.py", "stats.html"): shutil.copy(os.path.join(HERE, f), dir)
json.dump({"BASIC": "Clean up.\nExamples:\n<text>a</text>\nA.\n\nGo."}, open(os.path.join(dir, "prompts.json"), "w"))

class Fake:
    """An Ollama: [mode] is ok, stuck, broken or cold (no model loaded)."""
    def __init__(self, port=0):
        self.mode, self.order, self.now, self.most, self.lock, fake = "ok", [], 0, 0, threading.Lock(), self
        class H(BaseHTTPRequestHandler):
            def log_message(self, *a): pass
            def say(self, code, o):
                out = json.dumps(o).encode(); self.send_response(code); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out)
            def do_GET(self): self.say(200, {"models": [] if fake.mode == "cold" else [{"name": "gemma4:e4b-32k"}]})
            def do_POST(self):
                q = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.path == "/api/generate": time.sleep(3); return self.say(200, {})
                text = q["messages"][-1]["content"].split("\n")[1]
                with fake.lock: fake.order.append(text); fake.now += 1; fake.most = max(fake.most, fake.now)
                time.sleep(5 if fake.mode == "stuck" else 0.5)
                with fake.lock: fake.now -= 1
                try: self.say(500 if fake.mode == "broken" else 200, {"message": {"content": text.upper()}})
                except OSError: pass
        self.srv = ThreadingHTTPServer(("127.0.0.1", port), H); self.port = self.srv.server_port
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
    def off(self): self.srv.shutdown(); self.srv.server_close()

main, spare = Fake(), Fake()
with socket.socket() as s: s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]
env = dict(os.environ, LARK_STATS_DB=os.path.join(dir, "stats.sqlite"), LARK_FEEDBACK_DB=os.path.join(dir, "feedback.sqlite"), LARK_LOG_DIR=dir, LARK_LISTEN=f"127.0.0.1:{port}", LARK_OLLAMA=f"http://127.0.0.1:{main.port}", LARK_OLLAMA_SPARE=f"http://127.0.0.1:{spare.port}",
           LARK_QUEUE_WAIT="1.8", LARK_QUEUE_MAX="8", LARK_CONCURRENT="", LARK_OLLAMA_TIMEOUT="1.5", LARK_WATCH_EVERY="0.3")
gateway = subprocess.Popen([sys.executable, os.path.join(dir, "gateway.py")], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, cwd=dir)
count = 0
def ask(name):
    global count; count += 1
    r = urllib.request.Request(f"http://127.0.0.1:{port}/v1/cleanup", json.dumps({"style": "BASIC", "text": name}).encode(), {"X-Forwarded-For": f"10.0.{count // 250}.{count % 250}"})
    t = time.time()
    try: code = urllib.request.urlopen(r).status
    except urllib.error.HTTPError as e: code = e.code
    return code, time.time() - t
def rush(tag, n):
    out = [None] * n
    def one(i): out[i] = ask(f"{tag}{i:02}")
    ts = [threading.Thread(target=one, args=(i,)) for i in range(n)]
    for t in ts: t.start(); time.sleep(0.02)
    for t in ts: t.join()
    return out
def forget():
    for f in (main, spare): f.order.clear(); f.most = 0
try:
    for _ in range(50):
        try: urllib.request.urlopen(f"http://127.0.0.1:{port}/v1/health"); break
        except OSError: time.sleep(0.1)
    time.sleep(0.5)

    for i in range(3): assert ask(f"a{i}")[0] == 200
    assert len(main.order) == 3 and not spare.order, "the spare was asked though the main server was free"

    forget(); assert [c for c, _ in rush("b", 2)] == [200, 200]
    assert main.order == ["b00"] and spare.order == ["b01"], "a busy main server: the next goes to the spare"

    forget(); r = rush("c", 14)
    # One on each and 8 waiting; 4 turned away at once. 1.8 s later the last two in line give up.
    codes = collections.Counter(c for c, _ in r)
    assert main.most == spare.most == 1 and codes == {200: 8, 503: 6}, (codes, main.most, spare.most)
    both = sorted(main.order + spare.order); assert both == [f"c{i:02}" for i in range(8)], both
    assert main.order == sorted(main.order) and spare.order == sorted(spare.order), "out of order"
    assert all(t < 0.3 for _, t in r[10:]), r

    forget(); spare.mode = "cold"; time.sleep(0.8); r = rush("d", 3)
    assert [c for c, _ in r] == [200] * 3 and not spare.order, "a spare without the model must not be asked"
    spare.mode = "ok"; time.sleep(3.6)

    forget(); main.mode = "broken"; c, t = ask("e0"); assert c == 200 and "e0" in spare.order and t < 1.5, (c, t)
    main.mode = "ok"; time.sleep(0.8)

    forget(); main.mode = "stuck"; c, t = ask("f0"); assert c == 200 and "f0" in spare.order and t < 2.5, (c, t)
    main.mode = "ok"; time.sleep(0.8); forget(); ask("f1"); assert main.order == ["f1"], "the main server is used again once it's back"

    forget(); p = main.port; main.off(); time.sleep(0.8); r = rush("g", 3)
    assert [c for c, _ in r] == [200] * 3 and len(spare.order) == 3 and r[0][1] < 0.8, ("main off", r)

    spare.off(); time.sleep(0.8); c, t = ask("h0"); assert c == 502 and t < 2, ("both off", c, t)

    main = Fake(p); time.sleep(0.8); assert ask("i0")[0] == 200, "back after a restart"
    assert [c for c, _ in rush("j", 3)] == [200] * 3
finally:
    gateway.terminate(); log = gateway.communicate()[0]; shutil.rmtree(dir)
assert not re.search(r"\b[a-j]\d\d?\b", log) and "Traceback" not in log, log
assert re.search(r"host=spare wait=\d+ ahead=\d+ ms=\d+ result=ok", log) and re.search(r"wait=\d+ ahead=8 result=busy", log), log
print("ok: main first, spare when it's busy, broken, stuck or off; in order; a cold spare isn't used; nothing said is logged")
