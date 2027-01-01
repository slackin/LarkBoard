"""LarkBoard Cloud's usage and health, for the admin page (/admin/stats/, home network and WireGuard only, like feedback.py).

What's kept, in SQLite on the router: one row per request (time, style, sizes, durations, result, app version), and one
health check a minute. Never what was said, nor any address. Rows go after KEEP_DAYS, as the privacy policy promises for
request records; what stays is each day's totals. Standard library only.
"""
import collections
import datetime
import glob
import gzip
import json
import os
import re
import shutil
import socket
import sqlite3
import ssl
import threading
import time
import urllib.parse

DB_PATH = os.environ.get("LARK_STATS_DB", "/var/lib/larkboard-cloud/stats.sqlite")
LOG_DIR = os.environ.get("LARK_LOG_DIR", "/var/log/larkboard-cloud")
PUBLIC_ORIGIN = os.environ.get("LARK_PUBLIC_ORIGIN", "https://larkboard.slack.pugbot.net")
PAGE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "stats.html")
KEEP_DAYS = 31
HOST_NAMES = {"main": "Blue AI", "spare": "Fireplace"}
RANGES = ("24h", "7d", "30d", "all")
# Turned away or failed: the words went in as heard. "upstream_…" isn't here: that's one server failing, before the other is asked.
FAILED = ("busy", "rate_limited", "unavailable", "empty")

_lock = threading.RLock()
_db = None
_started = time.time()
_live = {"public": None, "public_at": 0, "cert_days": None}


def db():
    global _db
    if _db is None:
        os.makedirs(os.path.dirname(DB_PATH), exist_ok=True)
        _db = sqlite3.connect(DB_PATH, check_same_thread=False)
        _db.executescript("""pragma journal_mode = wal; pragma synchronous = normal;
            create table if not exists requests (t integer not null, style text, host text, chars integer, out integer,
                wait integer, ahead integer, ms integer, result text not null, app text);
            create index if not exists requests_t on requests (t);
            create table if not exists health (t integer primary key, main integer, spare integer);
            create table if not exists days (day text primary key, totals text not null);""")
        _db.commit()
    return _db


def _int(v):
    try:
        return int(v)
    except (TypeError, ValueError):
        return None


def _insert(t, f):
    db().execute("insert into requests values (?,?,?,?,?,?,?,?,?,?)",
                 (int(t), f.get("style"), f.get("host"), _int(f.get("chars")), _int(f.get("out")), _int(f.get("wait")),
                  _int(f.get("ahead")), _int(f.get("ms")), str(f.get("result")), f.get("app")))


def record(fields):
    """Takes what the gateway logs; keeps the requests. Never in a request's way: a failure here is only the page's loss."""
    if "style" not in fields:
        return
    try:
        with _lock:
            _insert(time.time(), fields)
            db().commit()
    except (sqlite3.Error, OSError):
        pass


def app_version(user_agent):
    m = re.match(r"LarkBoard/(\d{1,3}(?:\.\d{1,3}){1,3})", user_agent or "")
    return m.group(1) if m else None


def _import_logs():
    """The first time: what the log files still have from before this page existed."""
    with _lock:
        if db().execute("select 1 from requests limit 1").fetchone():
            return
        for path in sorted(glob.glob(os.path.join(LOG_DIR, "gateway.log*"))):
            try:
                with (gzip.open if path.endswith(".gz") else open)(path, "rt", encoding="utf-8", errors="replace") as log:
                    for l in log:
                        f = dict(re.findall(r"(\w+)=(\S+)", l))
                        if "style" in f and "result" in f:
                            try:
                                t = time.mktime(time.strptime(l[:19], "%Y-%m-%dT%H:%M:%S"))
                            except ValueError:
                                continue
                            if t < _started:
                                _insert(t, f)
            except OSError:
                pass
        db().commit()


# ---- Adding up ------------------------------------------------------------------------------

def _pct(values, p):
    v = sorted(values)
    return v[min(len(v) - 1, int(len(v) * p))] if v else None


def _split(style):
    """("Grammar", "es"): what was asked for, and in which language. A translation says only what it's into."""
    lang = None
    if style.startswith(("PT_", "ES_", "FR_", "SV_")):
        lang, style = style[:2].lower(), style[3:]
    elif not style.startswith("TO_"):
        lang = "en"
    return style, lang


def totals(rows):
    """Adds up rows of (t, style, host, chars, out, wait, ahead, ms, result, app)."""
    asked = [r for r in rows if not r[8].startswith("upstream_")]
    ok = [r for r in asked if r[8] == "ok"]
    count = lambda values: dict(collections.Counter(v for v in values if v))
    kinds = [_split(r[1] or "") for r in asked]
    return {
        "n": len(asked), "ok": len(ok), "dictations": sum(k == "BASIC" for k, _ in kinds),
        "chars": sum(r[3] or 0 for r in ok), "p50": _pct([r[7] for r in ok if r[7] is not None], .5),
        "p95": _pct([r[7] for r in ok if r[7] is not None], .95),
        "waited": sum((r[6] or 0) > 0 for r in asked), "hiccups": len(rows) - len(asked),
        "results": count(r[8] for r in asked), "styles": count(k for k, _ in kinds), "langs": count(l for _, l in kinds),
        "hosts": count(r[2] for r in ok), "apps": count(r[9] for r in asked),
    }


def _merge(parts):
    """Several days' totals as one. Medians can't be added up: these are the days' own, weighted by their requests."""
    out = totals([])
    for key in ("n", "ok", "dictations", "chars", "waited", "hiccups"):
        out[key] = sum(p.get(key, 0) for p in parts)
    for key in ("results", "styles", "langs", "hosts", "apps"):
        c = collections.Counter()
        for p in parts:
            c.update(p.get(key, {}))
        out[key] = dict(c)
    for key in ("p50", "p95"):
        timed = [(p[key], p["ok"]) for p in parts if p.get(key) is not None and p["ok"]]
        out[key] = round(sum(v * n for v, n in timed) / sum(n for _, n in timed)) if timed else None
    return out


def _midnight(day):
    return int(time.mktime(day.timetuple()))


def _rows(since, until=None):
    with _lock:
        return db().execute("select * from requests where t >= ? and t < ? order by t", (int(since), int(until or time.time() + 60))).fetchall()


def tidy():
    """Adds up each finished day, then lets go of rows older than KEEP_DAYS."""
    today = datetime.date.today()
    with _lock:
        first = db().execute("select min(t) from requests").fetchone()[0]
        done = {d for d, in db().execute("select day from days")}
        day = datetime.date.fromtimestamp(first) if first else today
        while day < today:
            if day.isoformat() not in done:
                rows = _rows(_midnight(day), _midnight(day + datetime.timedelta(1)))
                db().execute("insert into days values (?,?)", (day.isoformat(), json.dumps(totals(rows))))
            day += datetime.timedelta(1)
        old = _midnight(today - datetime.timedelta(KEEP_DAYS))
        db().execute("delete from requests where t < ?", (old,))
        db().execute("delete from health where t < ?", (old,))
        db().commit()


def _buckets(range_, now):
    """The range as [(start, end)], on whole hours or days."""
    today = datetime.date.fromtimestamp(now)
    if range_ == "24h":
        hour = int(now) // 3600 * 3600
        return [(t, t + 3600) for t in range(hour - 23 * 3600, hour + 1, 3600)]
    if range_ == "7d":
        start = _midnight(today - datetime.timedelta(6))
        return [(t, t + 3 * 3600) for t in range(start, int(now) + 1, 3 * 3600)]
    days = [today - datetime.timedelta(i) for i in range(29, -1, -1)]
    return [(_midnight(d), _midnight(d + datetime.timedelta(1))) for d in days]


def usage(range_):
    now = time.time()
    if range_ == "all":
        today = datetime.date.today()
        with _lock:
            days = [(datetime.date.fromisoformat(d), json.loads(t)) for d, t in db().execute("select * from days order by day")]
        days = [(d, t) for d, t in days if d < today] + [(today, totals(_rows(_midnight(today))))]
        # Weeks once there are too many days to tell apart.
        size = 7 if len(days) > 120 else 1
        groups = [days[i:i + size] for i in range(0, len(days), size)]
        return {"total": _merge([t for _, t in days]), "before": None, "heat": None, "step": size * 86400,
                "series": [_point(_midnight(g[0][0]), _merge([t for _, t in g])) for g in groups]}
    buckets = _buckets(range_, now)
    rows = _rows(buckets[0][0])
    grouped, i = [[] for _ in buckets], 0
    for r in rows:
        while i < len(buckets) - 1 and r[0] >= buckets[i][1]:
            i += 1
        grouped[i].append(r)
    before = None
    if range_ != "30d":  # there are no older rows to compare a month with
        start = buckets[0][0]
        since = start - (now - start)
        with _lock:
            first = db().execute("select min(t) from requests").fetchone()[0]
        # Only if the records go back that far: half a period would make the growth look twice as big.
        if first and first <= since:
            before = totals(_rows(since, start))
    heat = None
    if range_ != "24h":
        heat = [[0] * 24 for _ in range(7)]
        for r in rows:
            if not r[8].startswith("upstream_"):
                t = time.localtime(r[0])
                heat[t.tm_wday][t.tm_hour] += 1
    return {"total": totals(rows), "before": before, "heat": heat, "step": buckets[0][1] - buckets[0][0],
            "series": [_point(b[0], totals(g)) for b, g in zip(buckets, grouped)]}


def _point(t, x):
    return {"t": t, "n": x["n"], "failed": x["n"] - x["ok"], "dictations": x["dictations"], "p50": x["p50"], "p95": x["p95"]}


# ---- Health -----------------------------------------------------------------------------------

def uptime(range_):
    """For each server: the share of checks it passed, and 60 slices of the range: "up", "part", "down" or none (not checked)."""
    now = time.time()
    span = {"24h": 86400, "7d": 7 * 86400}.get(range_, 30 * 86400)
    start, n = now - span, 60
    with _lock:
        rows = db().execute("select t, main, spare from health where t >= ?", (int(start),)).fetchall()
    out = {}
    for k, host in enumerate(HOST_NAMES, 1):
        slices = [[0, 0] for _ in range(n)]
        for r in rows:
            if r[k] is not None:
                s = slices[min(n - 1, int((r[0] - start) / span * n))]
                s[0] += r[k]
                s[1] += 1
        checks = sum(s[1] for s in slices)
        out[host] = {"share": sum(s[0] for s in slices) / checks if checks else None,
                     "slices": [None if not c else "up" if up == c else "down" if not up else "part" for up, c in slices]}
    return {"start": int(start), "slice": span / n, "hosts": out}


def _check_public():
    """The way in from outside: the certificate, Apache and this gateway behind it."""
    name = urllib.parse.urlsplit(PUBLIC_ORIGIN).hostname
    try:
        with socket.create_connection(("127.0.0.1", 443), timeout=8) as raw, \
                ssl.create_default_context().wrap_socket(raw, server_hostname=name) as s:
            _live["cert_days"] = int((ssl.cert_time_to_seconds(s.getpeercert()["notAfter"]) - time.time()) / 86400)
            s.sendall(f"GET /v1/health HTTP/1.1\r\nHost: {name}\r\nConnection: close\r\n\r\n".encode())
            _live["public"] = b" 200 " in s.recv(64)
    except (OSError, ValueError, KeyError):
        _live["public"] = False
    _live["public_at"] = time.time()


def status(hosts, line, feedback_waiting):
    """Now: each part, and what needs attention, the worst first."""
    now = time.time()
    hour = totals(_rows(now - 3600))
    with _lock:
        last = db().execute("select max(t) from requests where result = 'ok'").fetchone()[0]
        problems = db().execute("select t, style, host, ms, result from requests where result != 'ok' order by t desc limit 15").fetchall()
    ready = {h.name: h.ready for h in hosts}
    disk = shutil.disk_usage(os.path.dirname(DB_PATH) or "/")
    issues = []
    if not any(ready.values()):
        issues.append(["critical", "No AI server is available. Dictation goes in without cleanup."])
    elif not ready.get("main"):
        issues.append(["critical", f"{HOST_NAMES['main']} is down. {HOST_NAMES['spare']} is doing all the work."])
    elif not all(ready.values()):
        issues.append(["warning", f"{HOST_NAMES['spare']} is down, so there's no backup. Cleanups still work."])
    if _live["public"] is False:
        issues.append(["critical", "The public address doesn't answer, so phones can't reach LarkBoard Cloud."])
    if hour["n"] >= 10 and hour["ok"] / hour["n"] < .95:
        issues.append(["warning", f"{hour['n'] - hour['ok']} of {hour['n']} requests failed in the last hour."])
    if _live["cert_days"] is not None and _live["cert_days"] < 14:
        issues.append(["warning", f"The website certificate runs out in {_live['cert_days']} days. It should have renewed by now."])
    if disk.free / disk.total < .05:
        issues.append(["warning", f"The router's disk is nearly full: {disk.free / 1e9:.1f} GB left."])
    issues.sort(key=lambda i: i[0] != "critical")
    return {
        "now": int(now), "issues": issues, "last_ok": last, "hour": {"n": hour["n"], "failed": hour["n"] - hour["ok"], "p50": hour["p50"]},
        "hosts": [{"id": h.name, "name": HOST_NAMES.get(h.name, h.name), "ready": h.ready, "busy": h.places - h.free, "places": h.places,
                   "ping": h.ping, "model": h.model, "since": h.since} for h in hosts],
        "waiting": len(line.waiting), "public": _live["public"], "cert_days": _live["cert_days"], "started": int(_started),
        "disk_free": disk.free, "disk_total": disk.total, "feedback": feedback_waiting,
        "problems": [{"t": t, "style": s, "host": HOST_NAMES.get(h, h), "ms": ms, "result": r} for t, s, h, ms, r in problems],
    }


def _loop(hosts):
    """A health check a minute; the public address every ten; tidying up every hour."""
    minute = 0
    while True:
        try:
            if minute % 10 == 0:
                _check_public()
            ready = {h.name: int(h.ready) for h in hosts}
            with _lock:
                db().execute("insert or replace into health values (?,?,?)", (int(time.time()), ready.get("main"), ready.get("spare")))
                db().commit()
            if minute % 60 == 0:
                tidy()
        except (sqlite3.Error, OSError):
            pass
        minute += 1
        time.sleep(60)


def start(hosts):
    _import_logs()
    # The servers' first checks come first: until then they only count as up.
    threading.Timer(8, _loop, (hosts,)).start()


def report(range_, hosts, line, feedback_waiting):
    range_ = range_ if range_ in RANGES else "7d"
    return {"range": range_, **usage(range_), "uptime": uptime(range_), "status": status(hosts, line, feedback_waiting)}


def page():
    with open(PAGE, encoding="utf-8") as f:
        return f.read()
