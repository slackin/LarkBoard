#!/usr/bin/env python3
"""Sums up the Cloud gateway's log: how many cleanups, how long they took and waited, and how many were turned away.
The log has times, styles, sizes and results, never what was said. Kept about a month.

Usage: server/timings.py            (reads it from the router)
       server/timings.py file...    (saved copies)
"""
import collections, re, subprocess, sys

if sys.argv[1:]: text = "".join(open(f, encoding="utf-8", errors="replace").read() for f in sys.argv[1:])
else:
    text = subprocess.run(["ssh", "root@10.42.1.1", "cd /var/log/larkboard-cloud && { zcat gateway.log-*.gz 2>/dev/null; cat gateway.log; }"],
                          capture_output=True, text=True).stdout
rows = []
for l in text.splitlines():
    f = dict(re.findall(r"(\w+)=(\S+)", l))
    if re.match(r"\d{4}-", l) and "style" in f: rows.append((l[:19], f))
if not rows: sys.exit("No cleanups in the log.")
rows.sort(key=lambda r: r[0])

def spread(values):
    v = sorted(values)
    return f"median {v[len(v) // 2]}, 95% under {v[int(len(v) * .95)]}, longest {v[-1]} ms" if v else "none"
def sums(name, some):
    ok = [f for _, f in some if f["result"] == "ok"]
    waits = [int(f["wait"]) for _, f in some if "wait" in f]
    print(f"{name}: {len(some)} cleanups, results {dict(collections.Counter(f['result'] for _, f in some))}")
    print(f"  took:   {spread(int(f['ms']) for f in ok)}")
    hosts = collections.Counter(f["host"] for f in ok if "host" in f)
    if hosts: print("  by:     " + ", ".join(f"{n} on the {h} server" for h, n in hosts.most_common()))
    if waits: print(f"  waited: {spread(waits)}; {sum('ahead' in f and int(f['ahead']) > 0 for _, f in some)} found others in line, at most {max(int(f.get('ahead', 0)) for _, f in some)} ahead")
sums(f"{rows[0][0]} to {rows[-1][0]}", rows)
for day in sorted({t[:10] for t, _ in rows})[-14:]: sums(day, [r for r in rows if r[0].startswith(day)])
print("busiest minutes:", ", ".join(f"{m} ({n})" for m, n in collections.Counter(t[:16] for t, _ in rows).most_common(3)))
