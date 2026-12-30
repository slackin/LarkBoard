"""LarkBoard in-app feedback: received by the gateway, kept here until a developer reviews it.

Flow: the app POSTs a report to /v1/feedback; it waits in a private SQLite queue on the router. The
review page (/admin/, reachable only from the home network and WireGuard; Apache enforces that)
lists reports with Approve, Reject and Delete. Approving files a GitHub issue on the public repo,
without the reporter's email: through the API when a token is in TOKEN_FILE, otherwise by opening GitHub's new-issue form already filled in.

Each new report is also emailed to MAIL_TO, our own mailbox, by our own mail server (over WireGuard),
with the reporter's address, if they gave one, to reply to.

Nothing here logs a report's text. Standard library only.
"""
import html
import json
import os
import re
import smtplib
import sqlite3
import ssl
import threading
import time
import urllib.parse
import urllib.request
from email.message import EmailMessage
from email.utils import formatdate, make_msgid

DB_PATH = os.environ.get("LARK_FEEDBACK_DB", "/var/lib/larkboard-cloud/feedback.sqlite")
GITHUB_REPO = os.environ.get("LARK_GITHUB_REPO", "slackin/LarkBoard")
# A fine-grained GitHub token (Issues: read and write, on GITHUB_REPO only), in a file readable only by
# the service, so it never shows in the process list. No file: Approve opens GitHub's form instead.
TOKEN_FILE = os.environ.get("LARK_GITHUB_TOKEN_FILE", "/etc/larkboard-cloud/github-token")


def github_token():
    try:
        with open(TOKEN_FILE, encoding="utf-8") as f:
            return f.read().strip()
    except OSError:
        return ""
PUBLIC_ORIGIN = os.environ.get("LARK_PUBLIC_ORIGIN", "https://larkboard.slack.pugbot.net")

# Where new reports are announced, and the mail server that takes them (empty: no emails).
MAIL_TO = os.environ.get("LARK_FEEDBACK_MAIL", "larkboard@halcyon.tel")
MAIL_SERVER = os.environ.get("LARK_MAIL_SERVER", "10.10.0.4")

KINDS = {"bug": "Bug", "idea": "Idea", "other": "Other"}
LABELS = {"bug": ["feedback", "bug"], "idea": ["feedback", "enhancement"], "other": ["feedback"]}
MAX_MESSAGE = 4000
MAX_FIELD = 120
PER_HOUR = 5
PER_DAY = 20
EMAIL = re.compile(r"^[^@\s]{1,64}@[^@\s]{1,190}\.[^@\s]{2,}$")

_lock = threading.Lock()
_db = None
_recent = {}  # addr -> [timestamps]


def db():
    global _db
    if _db is None:
        os.makedirs(os.path.dirname(DB_PATH), exist_ok=True)
        _db = sqlite3.connect(DB_PATH, check_same_thread=False)
        _db.row_factory = sqlite3.Row
        _db.execute("""create table if not exists feedback (
            id integer primary key autoincrement,
            created text not null,
            kind text not null,
            message text not null,
            email text,
            app_version text, android text, device text, engine text,
            status text not null default 'new',   -- new, approved, rejected
            issue_url text,
            decided text)""")
        _db.commit()
    return _db


def allow(addr):
    """At most PER_HOUR reports an hour and PER_DAY a day from one address."""
    now = time.time()
    with _lock:
        if len(_recent) > 20000:
            _recent.clear()
        times = [t for t in _recent.get(addr, []) if now - t < 86400]
        if len([t for t in times if now - t < 3600]) >= PER_HOUR or len(times) >= PER_DAY:
            _recent[addr] = times
            return False
        times.append(now)
        _recent[addr] = times
        return True


def _field(req, name):
    v = req.get(name) or ""
    return v.strip()[:MAX_FIELD] if isinstance(v, str) else ""


def submit(req):
    """Validates and stores a report. Returns (http status, reply body)."""
    kind = req.get("kind")
    message = req.get("message")
    email = (req.get("email") or "").strip()
    if kind not in KINDS or not isinstance(message, str) or not isinstance(email, str):
        return 400, {"error": "bad_request"}
    message = message.strip()
    if not message:
        return 400, {"error": "empty"}
    if len(message) > MAX_MESSAGE:
        return 413, {"error": "too_large"}
    if email and not EMAIL.match(email):
        return 400, {"error": "bad_email"}
    with _lock:
        cur = db().execute(
            "insert into feedback (created, kind, message, email, app_version, android, device, engine) values (?,?,?,?,?,?,?,?)",
            (time.strftime("%Y-%m-%d %H:%M"), kind, message, email or None,
             _field(req, "app_version"), _field(req, "android"), _field(req, "device"), _field(req, "engine")))
        db().commit()
    # The report is safe already; the app doesn't wait for the email.
    threading.Thread(target=announce, args=(cur.lastrowid,), daemon=True).start()
    return 200, {"ok": True, "id": cur.lastrowid}


def announce(id_):
    """Emails report [id_] to MAIL_TO. A failure is logged, without the text; the report stays in the queue."""
    r = _row(id_)
    if r is None or not MAIL_TO or not MAIL_SERVER:
        return
    details = "\n".join(f"{name}: {r[key]}" for name, key in
                        (("LarkBoard", "app_version"), ("Android", "android"), ("Phone", "device"), ("Engine", "engine")) if r[key])
    m = EmailMessage()
    # One line, and no control characters: it's what someone typed.
    first = " ".join("".join(c if c.isprintable() else " " for c in r["message"]).split())
    m["Subject"] = f"LarkBoard {KINDS[r['kind']].lower()} #{id_}: " + (first if len(first) <= 70 else first[:69].rstrip() + "…")
    m["From"] = f"LarkBoard feedback <{MAIL_TO}>"
    m["To"] = MAIL_TO
    m["Date"] = formatdate(localtime=True)
    m["Message-ID"] = make_msgid(domain=MAIL_TO.split("@")[1])
    m["Auto-Submitted"] = "auto-generated"
    if r["email"]:
        m["Reply-To"] = r["email"]
    m.set_content(f"{r['message']}\n\n--\n{details}\n"
                  + (f"From: {r['email']} (reply to this email to answer them)\n" if r["email"] else "They left no email address.\n")
                  + f"\nReview it (home network or WireGuard): {PUBLIC_ORIGIN}/admin/\n")
    try:
        with smtplib.SMTP(MAIL_SERVER, 25, timeout=20) as s:
            # Reached by its WireGuard address, which no certificate names; the tunnel vouches for it.
            s.starttls(context=ssl._create_unverified_context())
            s.send_message(m)
        print(time.strftime("%Y-%m-%dT%H:%M:%S ") + f"feedback_mail={id_} result=ok", flush=True)
    except (OSError, smtplib.SMTPException, ValueError) as e:
        print(time.strftime("%Y-%m-%dT%H:%M:%S ") + f"feedback_mail={id_} result={type(e).__name__}", flush=True)


def _row(id_):
    with _lock:
        return db().execute("select * from feedback where id = ?", (id_,)).fetchone()


def waiting():
    with _lock:
        return db().execute("select count(*) from feedback where status = 'new'").fetchone()[0]


def _set(id_, **fields):
    cols = ", ".join(f"{k} = ?" for k in fields)
    with _lock:
        db().execute(f"update feedback set {cols} where id = ?", (*fields.values(), id_))
        db().commit()


def _issue(r):
    """The public issue: the report and device details, never the reporter's email."""
    first = r["message"].strip().splitlines()[0]
    title = f"[{KINDS[r['kind']]}] " + (first if len(first) <= 80 else first[:77].rstrip() + "…")
    details = " · ".join(x for x in [
        f"LarkBoard {r['app_version']}" if r["app_version"] else "",
        f"Android {r['android']}" if r["android"] else "",
        r["device"] or "",
        f"engine: {r['engine']}" if r["engine"] else "",
    ] if x)
    body = (r["message"].strip() + "\n\n---\n"
            + (f"{details}  \n" if details else "")
            + f"Sent from LarkBoard's in-app feedback on {r['created'][:10]}, filed after review.")
    return title, body, LABELS[r["kind"]]


def approve(id_):
    """Files the issue. Returns (redirect URL, notice)."""
    r = _row(id_)
    if r is None:
        return "/admin/", "That report is gone."
    title, body, labels = _issue(r)
    now = time.strftime("%Y-%m-%d %H:%M")
    token = github_token()
    if token:
        req = urllib.request.Request(
            f"https://api.github.com/repos/{GITHUB_REPO}/issues",
            json.dumps({"title": title, "body": body, "labels": labels}).encode(),
            {"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
             "Content-Type": "application/json", "User-Agent": "larkboard-feedback"})
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                url = json.load(resp)["html_url"]
        except Exception as e:
            return "/admin/", f"GitHub refused it ({getattr(e, 'code', type(e).__name__)}); nothing was filed."
        _set(id_, status="approved", issue_url=url, decided=now)
        return "/admin/", f"Filed #{url.rsplit('/', 1)[-1]} on GitHub."
    # No token: GitHub's own new-issue form, filled in; the developer submits it.
    url = f"https://github.com/{GITHUB_REPO}/issues/new?" + urllib.parse.urlencode(
        {"title": title, "body": body, "labels": ",".join(labels)})
    _set(id_, status="approved", issue_url=None, decided=now)
    return url, ""


def reject(id_):
    _set(id_, status="rejected", decided=time.strftime("%Y-%m-%d %H:%M"))
    return "/admin/", "Rejected."


def delete(id_):
    with _lock:
        db().execute("delete from feedback where id = ?", (id_,))
        db().commit()
    return "/admin/", "Deleted."


def same_origin(headers):
    """Admin actions only from the review page itself (no cross-site form posts)."""
    origin = headers.get("Origin") or headers.get("Referer") or ""
    return origin.startswith(PUBLIC_ORIGIN) or origin.startswith("http://127.0.0.1")


def page(notice=""):
    with _lock:
        rows = db().execute("select * from feedback order by (status = 'new') desc, id desc limit 300").fetchall()
    e = html.escape
    new = sum(1 for r in rows if r["status"] == "new")
    items = []
    for r in rows:
        title, _, _ = _issue(r)
        details = " · ".join(x for x in [r["app_version"] and f"LarkBoard {r['app_version']}", r["android"] and f"Android {r['android']}", r["device"], r["engine"]] if x)
        email = f'<a href="mailto:{e(r["email"])}?subject={e(urllib.parse.quote("Re: your LarkBoard feedback"))}">{e(r["email"])}</a> (private, never on GitHub)' if r["email"] else "no email"
        state = {"new": "New", "approved": "On GitHub" if r["issue_url"] else "Approved", "rejected": "Rejected"}[r["status"]]
        link = f' · <a href="{e(r["issue_url"])}">issue</a>' if r["issue_url"] else ""
        buttons = "" if r["status"] != "new" else (
            f'<form method="post" action="/admin/approve/{r["id"]}"><button class="go">Approve → GitHub</button></form>'
            f'<form method="post" action="/admin/reject/{r["id"]}"><button>Reject</button></form>')
        buttons += f'<form method="post" action="/admin/delete/{r["id"]}" onsubmit="return confirm(\'Delete this report?\')"><button class="del">Delete</button></form>'
        items.append(f'''<article class="{r['status']}">
  <header><span class="kind {r['kind']}">{e(KINDS[r['kind']])}</span> <b>{e(title.split('] ', 1)[-1])}</b>
    <span class="meta">#{r['id']} · {e(r['created'])} · {state}{link}</span></header>
  <p class="msg">{e(r['message'])}</p>
  <p class="meta">{e(details) or 'no device details'} · {email}</p>
  <div class="actions">{buttons}</div>
</article>''')
    token_note = "" if github_token() else '<p class="note">No GitHub token is set, so Approve opens GitHub\'s new-issue form, filled in, for you to submit. To file directly, put a token in /etc/larkboard-cloud/github-token.</p>'
    return f'''<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>LarkBoard feedback</title><style>
:root{{color-scheme:light dark;--bg:#f7f9ff;--card:#fff;--fg:#1c2340;--muted:#56607d;--line:#dde3f4;--sky:#3b6fe0}}
@media (prefers-color-scheme:dark){{:root{{--bg:#10142a;--card:#181e3a;--fg:#eef1fb;--muted:#a5aecb;--line:#2a3360;--sky:#7aa2f7}}}}
body{{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,sans-serif}}
main{{max-width:860px;margin:0 auto;padding:20px 16px 60px}} h1{{margin:0 0 4px}}
article{{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px 16px;margin:12px 0}}
article.approved,article.rejected{{opacity:.6}} .msg{{white-space:pre-wrap;margin:8px 0}} .meta,.note{{color:var(--muted);font-size:14px}}
.meta{{margin:0}} header .meta{{display:block}} .kind{{font-size:12px;font-weight:700;padding:2px 8px;border-radius:99px;background:var(--line)}}
.kind.bug{{background:#ffd9d9;color:#7a1010}} .kind.idea{{background:#d9f2e0;color:#0d5a2a}}
.actions{{display:flex;gap:8px;flex-wrap:wrap;margin-top:10px}} form{{margin:0}}
button{{font:inherit;border:1px solid var(--line);background:transparent;color:var(--fg);border-radius:99px;padding:6px 14px;cursor:pointer}}
button.go{{background:var(--sky);border-color:var(--sky);color:#fff}} button.del{{color:#c0392b}}
.notice{{background:var(--card);border-left:4px solid var(--sky);padding:8px 12px;border-radius:8px}} a{{color:var(--sky)}}
.tabs{{display:flex;gap:18px;margin-bottom:18px;font-weight:600}} .tabs a{{color:var(--muted);text-decoration:none;padding:4px 0}} .tabs a[aria-current]{{color:var(--fg);border-bottom:2px solid var(--sky)}}
</style></head><body><main>
<nav class="tabs"><a href="/admin/stats/">Usage and health</a><a href="/admin/" aria-current="page">Feedback</a></nav>
<h1>LarkBoard feedback</h1><p class="meta">{new} waiting for review · approved reports become public GitHub issues on {e(GITHUB_REPO)}, without the email</p>
{f'<p class="notice">{e(notice)}</p>' if notice else ''}{token_note}
{''.join(items) or '<p class="note">No feedback yet.</p>'}
</main></body></html>'''
