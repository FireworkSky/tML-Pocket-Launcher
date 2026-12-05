"""Export a committed launcher source snapshot and index it for channel Q&A."""

import argparse
import json
import re
import sqlite3
import subprocess
from contextlib import closing
from pathlib import Path
from urllib.parse import quote


EXTENSIONS = set(".kt .kts .java .cs .csproj .props .targets .cpp .c .h .hpp .xml .ts .tsx .js .jsx .mjs .py .ps1 .sh .md .gradle .cmake".split())
ROOTS = {"android", "managed", "ui", "scripts", "docs", "website"}


def export(destination):
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    entries = subprocess.check_output(["git", "ls-tree", "-rz", revision]).split(b"\0")
    destination.mkdir(parents=True, exist_ok=False)
    with subprocess.Popen(["git", "cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as git:
        for entry in filter(None, entries):
            header, name = entry.split(b"\t", 1)
            mode, _, oid = header.split()
            path = Path(name.decode())
            source = path.parts[0] in ROOTS and (path.suffix.lower() in EXTENSIONS or path.name == "CMakeLists.txt")
            if mode not in (b"100644", b"100755") or not (source or path.name in ("LICENSE", "README.zh-CN.md", "README.md")):
                continue
            git.stdin.write(oid + b"\n")
            git.stdin.flush()
            length = int(git.stdout.readline().split()[2])
            data = git.stdout.read(length)
            if len(data) != length or git.stdout.read(1) != b"\n":
                raise ValueError("incomplete git blob")
            target = destination / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        git.stdin.close()
    (destination / "REVISION").write_text(revision, encoding="ascii")


def terms(text):
    words = []
    for token in re.findall(r"[A-Za-z][A-Za-z0-9]*|[\u3400-\u9fff]+", text):
        if token.isascii():
            words.append(token.lower())
            parts = re.findall(r"[A-Z]+(?=[A-Z][a-z]|$)|[A-Z]?[a-z]+|[0-9]+", token)
            if len(parts) > 1:
                words.extend(p.lower() for p in parts)
        else:
            words.extend(token[i:i+2] for i in range(max(1, len(token)-1)))
    return " ".join(words)


def build_index(root):
    revision = (root / "REVISION").read_text(encoding="ascii").strip()
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise ValueError("invalid snapshot revision")
    dest = root / "source.sqlite3"
    temp = root / "source.sqlite3.tmp"
    temp.unlink(missing_ok=True)
    with closing(sqlite3.connect(temp)) as db:
        db.execute("CREATE TABLE snapshot (revision TEXT NOT NULL)")
        db.execute("INSERT INTO snapshot VALUES (?)", (revision,))
        db.execute("CREATE VIRTUAL TABLE chunks USING fts5(path_tokens, body_tokens, path UNINDEXED, start UNINDEXED, body UNINDEXED)")
        for file in sorted(root.rglob("*")):
            if not file.is_file() or file.name in {"REVISION", "LICENSE"} or file.name.startswith("source.sqlite3"):
                continue
            path = file.relative_to(root).as_posix()
            lines = file.read_text(encoding="utf-8-sig", errors="replace").splitlines()
            for start in range(0, len(lines), 20):
                body = "\n".join(lines[start:start+30])[:3500]
                db.execute("INSERT INTO chunks VALUES(?,?,?,?,?)", (terms(path), terms(body), path, start+1, body))
        db.commit()
    temp.replace(dest)


def search(index, query):
    tokens = list(dict.fromkeys(t for t in terms(query).split() if len(t) > 1))[:48]
    if not tokens:
        return "", []
    with closing(sqlite3.connect(index.resolve().as_uri()+"?mode=ro", uri=True)) as db:
        revision, = db.execute("SELECT revision FROM snapshot").fetchone()
        rows = db.execute(
            "SELECT path,start,body FROM chunks WHERE chunks MATCH ? ORDER BY bm25(chunks,2,1) LIMIT 5",
            (" OR ".join(f'"{t}"' for t in tokens),),
        ).fetchall()
    return revision, [dict(path=path, start=start, code=code) for path, start, code in rows]


def cited_answer(raw, revision, snippets):
    try:
        result = json.loads(raw)
        answer, index, evidence = result["answer"], result["source"], result["quote"]
    except (ValueError, KeyError, TypeError):
        return None
    if type(index) is not int or not 1 <= index <= len(snippets):
        return None
    if not isinstance(answer, str) or not 1 <= len(answer.strip()) <= 600 or re.search(r"https?://|www\.|@|\]\(", answer, re.I):
        return None
    if not isinstance(evidence, str) or len(evidence.strip()) < 6:
        return None
    snippet = snippets[index-1]
    offset = snippet["code"].find(evidence.strip())
    if offset < 0:
        return None
    line = snippet["start"] + snippet["code"][:offset].count("\n")
    repo = "tModLoader/tModLoader" if snippet.get("project") == "tModLoader" else "FireworkSky/tML-Pocket-Launcher"
    commit = snippet.get("revision", revision)
    url = f"https://github.com/{repo}/blob/{commit}/{quote(snippet['path'])}#L{line}"
    return f"【启动器自动助手】{answer.strip()}\n[{Path(snippet['path']).name} 第 {line} 行]({url})"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("export", "index"))
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    if args.action == "export":
        export(args.directory)
    else:
        build_index(args.directory)
