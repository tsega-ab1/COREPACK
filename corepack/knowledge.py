"""Knowledge store: four layers in one SQLite file (FTS5), kept in ~/.corepack."""
from __future__ import annotations

import contextlib
import hashlib
import json
import re
import shutil
import sqlite3
import time

from . import config

LAYERS = ("core", "project", "memory", "dynamic")
DYNAMIC_TTL = 24 * 3600   # dynamic layer = cache: entries expire unless pinned
CHUNK = 800

# Words too common to say anything about what a question is about.
STOP = frozenset(
    "a about an and are as at be but by can did do does for from had has have how i if in into is it its "
    "me my of on or our please show so tell than that the their them then there these they this to was "
    "we were what when where which who why will with would you your give".split())


def path():
    return config.home() / "knowledge.db"


@contextlib.contextmanager
def _conn():
    config.home().mkdir(parents=True, exist_ok=True)
    c = sqlite3.connect(path())
    c.row_factory = sqlite3.Row
    c.executescript("""
    CREATE TABLE IF NOT EXISTS docs(
      id INTEGER PRIMARY KEY, layer TEXT NOT NULL, source TEXT, title TEXT,
      text TEXT NOT NULL, hash TEXT UNIQUE, created REAL, expires REAL,
      pinned INTEGER DEFAULT 0);
    CREATE VIRTUAL TABLE IF NOT EXISTS docs_fts
      USING fts5(title, text, content='docs', content_rowid='id',
                 tokenize='porter unicode61');
    CREATE TRIGGER IF NOT EXISTS docs_ai AFTER INSERT ON docs BEGIN
      INSERT INTO docs_fts(rowid,title,text) VALUES (new.id,new.title,new.text); END;
    CREATE TRIGGER IF NOT EXISTS docs_ad AFTER DELETE ON docs BEGIN
      INSERT INTO docs_fts(docs_fts,rowid,title,text)
      VALUES ('delete',old.id,old.title,old.text); END;
    """)
    try:
        with c:
            yield c
    finally:
        c.close()


def _purge(c) -> int:
    return c.execute("DELETE FROM docs WHERE expires IS NOT NULL AND expires < ? AND pinned = 0",
                     (time.time(),)).rowcount


def purge() -> int:
    with _conn() as c:
        return _purge(c)


def _chunks(text: str) -> list[str]:
    out, cur = [], ""
    for p in re.split(r"\n\s*\n", text.strip()):
        if cur and len(cur) + len(p) > CHUNK:
            out.append(cur)
            cur = ""
        cur = (cur + "\n\n" + p).strip()
        while len(cur) > CHUNK * 2:
            out.append(cur[:CHUNK])
            cur = cur[CHUNK:]
    if cur:
        out.append(cur)
    return out


def add(layer: str, title: str, text: str, source: str = "", ttl: int | None = None,
        pinned: bool = False) -> int:
    """Chunk and store text. Returns how many new chunks were saved (duplicates skipped)."""
    if layer not in LAYERS:
        raise ValueError(f"layer must be one of {LAYERS}")
    if layer == "dynamic" and ttl is None:
        ttl = DYNAMIC_TTL
    now = time.time()
    exp = now + ttl if ttl else None
    saved = 0
    with _conn() as c:
        for ch in _chunks(text):
            h = hashlib.sha1(f"{layer}|{source}|{ch}".encode()).hexdigest()
            saved += c.execute(
                "INSERT OR IGNORE INTO docs(layer,source,title,text,hash,created,expires,pinned)"
                " VALUES (?,?,?,?,?,?,?,?)",
                (layer, source, title or "", ch, h, now, exp, int(pinned))).rowcount
    return saved


def _query(q: str) -> str:
    """Words to look for; snake_case names also search for their parts (engine_for -> engine)."""
    terms: list[str] = []
    for t in re.findall(r"\w{2,}", q.lower()):
        if t in STOP:
            continue
        terms.append(t)
        if "_" in t:
            terms.extend(p for p in t.split("_") if len(p) >= 2 and p not in STOP)
    return " OR ".join(f'"{t}"' for t in dict.fromkeys(terms[:16]))


def _identifiers(q: str) -> list[str]:
    """Names in the question that look like code (snake_case or camelCase): an exact match is worth a lot."""
    return [t for t in re.findall(r"[A-Za-z0-9_]{3,}", q) if "_" in t or re.search(r"[a-z][A-Z]", t)]


def search(query: str, layers=None, limit: int = 5) -> list[dict]:
    q = _query(query)
    layers = [l for l in (layers or LAYERS) if l in LAYERS]
    if not q or not layers:
        return []
    marks = ",".join("?" * len(layers))
    with _conn() as c:
        _purge(c)
        rows = c.execute(
            # title (the file path) counts four times as much as the text
            "SELECT d.id,d.layer,d.source,d.title,d.text,d.created,bm25(docs_fts, 4.0, 1.0) AS s FROM docs_fts "
            f"JOIN docs d ON d.id = docs_fts.rowid WHERE docs_fts MATCH ? AND d.layer IN ({marks}) "
            "ORDER BY s LIMIT ?", (q, *layers, max(limit * 6, 30))).fetchall()
    ids = [t.lower() for t in _identifiers(query)]
    hits = []
    for r in rows:
        low = r["text"].lower()
        score = -r["s"] + 2.0 * sum(1 for t in ids if t in low)
        hits.append({**{k: r[k] for k in ("id", "layer", "source", "title", "text", "created")}, "score": score})
    hits.sort(key=lambda h: -h["score"])
    per: dict = {}
    out = []
    for h in hits:                       # at most 2 chunks per file, so one file cannot fill the list
        key = h["source"] or h["id"]
        if per.get(key, 0) >= 2:
            continue
        per[key] = per.get(key, 0) + 1
        out.append({**h, "score": round(h["score"], 3)})
        if len(out) >= limit:
            break
    return out


def items(layer: str, limit: int = 50, offset: int = 0) -> list[dict]:
    with _conn() as c:
        _purge(c)
        rows = c.execute(
            "SELECT id,source,title,substr(text,1,160) AS preview,created,expires,pinned "
            "FROM docs WHERE layer=? ORDER BY created DESC LIMIT ? OFFSET ?",
            (layer, limit, offset)).fetchall()
    return [dict(r) for r in rows]


def delete(item_id: int) -> bool:
    with _conn() as c:
        return c.execute("DELETE FROM docs WHERE id=?", (item_id,)).rowcount > 0


def delete_source(layer: str, source: str) -> int:
    with _conn() as c:
        return c.execute("DELETE FROM docs WHERE layer=? AND source=?", (layer, source)).rowcount


def clear(layer: str) -> int:
    with _conn() as c:
        return c.execute("DELETE FROM docs WHERE layer=?", (layer,)).rowcount


def stats() -> dict:
    per = {l: {"chunks": 0, "sources": 0} for l in LAYERS}
    with _conn() as c:
        _purge(c)
        for r in c.execute("SELECT layer, COUNT(*) n, COUNT(DISTINCT source) s FROM docs GROUP BY layer"):
            per[r["layer"]] = {"chunks": r["n"], "sources": r["s"]}
    size = path().stat().st_size if path().exists() else 0
    return {"layers": per, "bytes": size, "path": str(path())}


def diagnose() -> list[tuple[str, str, str]]:
    """Fast, side-effect-free checks as (status, what, detail); status is ok, warn or fail."""
    probe = sqlite3.connect(":memory:")
    try:
        probe.execute("CREATE VIRTUAL TABLE t USING fts5(x)")
    except sqlite3.Error as e:
        return [("fail", "Search engine", f"this SQLite has no FTS5 support ({e})")]
    finally:
        probe.close()
    out = [("ok", "Search engine", f"SQLite {sqlite3.sqlite_version} with FTS5")]
    home = config.home()
    free = shutil.disk_usage(home if home.exists() else home.parent).free / 1e9
    out.append(("ok" if free >= 10 else "warn" if free >= 2 else "fail",
                "Disk space", f"{free:.1f} GB free"))
    if not path().exists():
        out.append(("ok", "Knowledge store", "empty, nothing saved yet"))
        return out
    try:
        st = stats()
    except sqlite3.Error as e:
        out.append(("fail", "Knowledge store", f"cannot open it: {e}"))
        return out
    n = sum(v["chunks"] for v in st["layers"].values())
    out.append(("ok", "Knowledge store", f"{n} chunks, {st['bytes'] // 1024} KB"))
    return out


CACHE_PREFIXES = ("web__", "fetch__")     # tool names (server__tool) whose results are worth keeping
CACHE_HOURS = 6


def _age(created) -> str:
    secs = max(0.0, time.time() - (created or time.time()))
    return f"{int(secs // 3600)} h ago" if secs >= 3600 else f"{max(1, int(secs // 60))} min ago"


FAILURE_HINTS = ("no results were found", "no results found", "bot detection", "rate limit", "too many requests",
                 "access denied", "timed out", "could not be reached", "captcha")
FAILURE_STARTS = ("error", "failed", "unable", "could not", "couldn't", "sorry", "no results", "nothing found")


def _looks_failed(name: str, text: str) -> bool:
    """Some tools report a failure as ordinary text with ok=true. Saving that would teach the pet it is true."""
    head = text.strip()[:300].lower()
    if head.startswith(FAILURE_STARTS) or any(h in head for h in FAILURE_HINTS):
        return True
    return name.endswith("search") and "http" not in text      # a real search result lists links


def remember_tool(name, arguments, result, prefixes=None, hours=None) -> bool:
    """Keep a web search or page fetch in the dynamic layer for a few hours, so it can be reused.

    Returns True if it was saved. Never raises: a problem here must not break a tool call.
    prefixes=None uses the defaults; an empty list (or hours=0) turns this off.
    """
    try:
        prefixes = CACHE_PREFIXES if prefixes is None else tuple(prefixes)
        if not prefixes or not isinstance(name, str) or not name.startswith(prefixes):
            return False
        if not isinstance(result, dict) or not result.get("ok"):
            return False
        text = result.get("text")
        if not isinstance(text, str) or len(text.strip()) < 40 or _looks_failed(name, text):
            return False
        args = arguments if isinstance(arguments, dict) else {}
        key = next((str(args[k]) for k in ("url", "query", "q") if args.get(k)), json.dumps(args, sort_keys=True))
        source = f"{name}: {key}"[:300]
        ttl = int(float(CACHE_HOURS if hours is None else hours) * 3600)
        if ttl <= 0:
            return False
        delete_source("dynamic", source)           # fetching the same thing again refreshes it
        return add("dynamic", source[:120], text, source=source, ttl=ttl) > 0
    except Exception:
        return False


def _last_user_text(msgs: list) -> str:
    for m in reversed(msgs):
        if isinstance(m, dict) and m.get("role") == "user":
            c = m.get("content")
            if isinstance(c, list):
                c = " ".join(p.get("text", "") for p in c if isinstance(p, dict))
            return c if isinstance(c, str) else ""
    return ""


def attach(payload: dict, layers=None, limit: int = 4, budget: int = 2400) -> int:
    """Add the best-matching stored chunks to a chat payload as extra instructions.

    Returns how many chunks were added. Never raises: a problem here must not break chat.
    layers=None searches all layers; an empty list turns retrieval off.
    """
    try:
        layers = list(LAYERS) if layers is None else [l for l in layers if l in LAYERS]
        msgs = payload.get("messages")
        if not layers or not isinstance(msgs, list) or not msgs:
            return 0
        question = _last_user_text(msgs).strip()
        hits = search(question[:500], layers, limit) if question else []
        lines, used, saved_web = [], 0, False
        for h in hits:
            chunk = h["text"][:800]
            if used + len(chunk) > budget:
                break
            used += len(chunk)
            tag = h["layer"] + (": " + h["title"] if h["title"] else "") + (" (" + h["source"] + ")" if h["source"] else "")
            if h["layer"] == "dynamic":
                saved_web = True
                tag += ", saved " + _age(h.get("created"))
            lines.append(f"[{tag}] {chunk}")
        if not lines:
            return 0
        block = ("Stored knowledge that may help with the latest question. It was retrieved by keyword, "
                 "so use it only if it is relevant, and say when you rely on it:\n" + "\n".join(lines))
        if saved_web:
            block += "\nPassages from the dynamic layer are saved web results: check how old they are before treating them as current."
        first = msgs[0]
        if isinstance(first, dict) and first.get("role") == "system" and isinstance(first.get("content"), str):
            msgs[0] = {**first, "content": first["content"] + "\n\n" + block}
        else:
            msgs.insert(0, {"role": "system", "content": block})
        return len(lines)
    except Exception:
        return 0
