#!/usr/bin/env python3
"""Tests the gateway's line (Line in gateway.py), then the gateway itself against a pretend, slow Ollama. Nothing real
is called. Usage: server/test_line.py"""
import collections, json, os, re, shutil, socket, subprocess, sys, tempfile, threading, time, urllib.error, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
dir = tempfile.mkdtemp()
for f in ("gateway.py", "feedback.py"): shutil.copy(os.path.join(HERE, f), dir)
json.dump({"BASIC": "Clean up.\nExamples:\n<text>a</text>\nA.\n\nGo."}, open(os.path.join(dir, "prompts.json"), "w"))

order, now, most = [], 0, 0
lock = threading.Lock()
class Slow(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_POST(self):
        global now, most
        text = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["messages"][-1]["content"].split("\n")[1]
        with lock: order.append(text); now += 1; most = max(most, now)
        time.sleep(0.5)
        with lock: now -= 1
        out = json.dumps({"message": {"content": text.upper()}}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out)
ollama = ThreadingHTTPServer(("127.0.0.1", 0), Slow); threading.Thread(target=ollama.serve_forever, daemon=True).start()
with socket.socket() as s: s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]
env = dict(os.environ, LARK_LISTEN=f"127.0.0.1:{port}", LARK_OLLAMA=f"http://127.0.0.1:{ollama.server_port}", LARK_QUEUE_WAIT="1.8", LARK_QUEUE_MAX="8", LARK_CONCURRENT="")
gateway = subprocess.Popen([sys.executable, os.path.join(dir, "gateway.py")], env=env, stdout=subprocess.PIPE, text=True, cwd=dir)
try:
    for _ in range(50):
        try: urllib.request.urlopen(f"http://127.0.0.1:{port}/v1/health"); break
        except OSError: time.sleep(0.1)
    results = {}
    def ask(n):
        r = urllib.request.Request(f"http://127.0.0.1:{port}/v1/cleanup", json.dumps({"style": "BASIC", "text": f"t{n:02}"}).encode(),
                                   {"X-Forwarded-For": f"10.0.0.{n}"})
        began = time.time()
        try: code = urllib.request.urlopen(r).status
        except urllib.error.HTTPError as e: code = e.code
        results[n] = (code, time.time() - began)
    threads = [threading.Thread(target=ask, args=(n,)) for n in range(14)]
    for t in threads: t.start(); time.sleep(0.02)
    for t in threads: t.join()
    # 2 run at once and 8 wait. Those served within 1.8 s: 2 + 2 + 2 + 2. The last 2 in line give up; 4 are turned away at once.
    codes = collections.Counter(c for c, _ in results.values())
    assert most == 2, most
    assert order == sorted(order), order
    assert codes == {200: 8, 503: 6}, (codes, results)
    assert all(results[n][1] < 0.3 for n in range(10, 14)), results
    ask(20); assert results[20][0] == 200 and results[20][1] < 0.8, "places weren't given back"
finally:
    gateway.terminate(); log = gateway.communicate()[0]; shutil.rmtree(dir)
assert not re.search(r"t\d\d", log), "text in the log"
assert re.search(r"wait=\d+ ahead=\d+ ms=\d+ result=ok", log) and re.search(r"wait=\d+ ahead=8 result=busy", log), log
print("ok: 2 at once, in order, 4 turned away at once, 2 after waiting; nothing said is logged")
