"""Linux-side queue. The SSH forced command accepts a single JSON request."""

import hashlib
import json
import re
import secrets
import sqlite3
import sys
import time
from pathlib import Path

DB = Path("/var/lib/tml-channel/repair.sqlite3")
BUG = re.compile(r"闪退|崩溃|卡死|黑屏|失效|报错|异常|无法|失败|不起作用|不生效|打不开|不能|crash|exception|bug\b|error\b|freeze|doesn.t work", re.I)


def connect(path=DB):
    db = sqlite3.connect(path, timeout=20)
    db.execute("""CREATE TABLE IF NOT EXISTS reports
        (id TEXT PRIMARY KEY, report TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'queued',
         lease TEXT DEFAULT '', due INTEGER DEFAULT 0, result TEXT DEFAULT '', created INTEGER NOT NULL)""")
    return db


def enqueue(feed, text):
    if not BUG.search(text):
        return
    clean = re.sub(r"(?i)(?:sk-|gh[pousr]_|github_pat_)[\w-]{8,}|[\w.+-]+@[\w.-]+\.\w+|(?:bearer|password|密码|token|api[_ -]?key)\s*[:=： ]\s*\S+", "[redacted]", text[:6000])
    identifier = hashlib.sha256(feed.encode()).hexdigest()[:24]
    db = connect()
    try:
        with db:
            db.execute("INSERT OR IGNORE INTO reports(id,report,created) VALUES(?,?,?)", (identifier, clean, int(time.time())))
    finally:
        db.close()


def rpc(db, req):
    now = int(time.time())
    with db:
        db.execute("BEGIN IMMEDIATE")
        if req["op"] == "ping":
            return {"ready": True}
        if req["op"] == "claim":
            row = db.execute("SELECT id,report FROM reports WHERE state IN ('queued','leased') AND due<=? ORDER BY due,created LIMIT 1", (now,)).fetchone()
            if not row:
                return None
            lease = secrets.token_hex(16)
            db.execute("UPDATE reports SET state='leased',lease=?,due=? WHERE id=?", (lease, now+3600, row[0]))
            return dict(id=row[0], report=row[1], lease=lease)
        state = req.get("state")
        if req["op"] != "finish" or state not in ("pr", "triaged", "queued"):
            raise ValueError("invalid request")
        count = db.execute("UPDATE reports SET state=?,lease='',due=?,result=? WHERE id=? AND state='leased' AND lease=?",
                           (state, now+1200, str(req["result"])[:500], req["id"], req["lease"])).rowcount
        if count != 1:
            raise ValueError("stale lease")
        return {"ok": True}


if __name__ == "__main__":
    print(json.dumps(rpc(connect(), json.loads(sys.stdin.buffer.readline(8192)))))
