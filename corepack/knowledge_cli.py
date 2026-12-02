"""Load files and folders into the knowledge store, and look after what is in it.

    python3 -m corepack.knowledge_cli add ~/COREPACK --layer project --dry-run
    python3 -m corepack.knowledge_cli add ~/COREPACK --layer project
    python3 -m corepack.knowledge_cli list
    python3 -m corepack.knowledge_cli search "how does the gateway pick an engine"
    python3 -m corepack.knowledge_cli remove ~/COREPACK --layer project
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

from . import knowledge, ui

MAX_BYTES = 300_000
TEXT_SUFFIXES = {
    ".md", ".txt", ".rst", ".py", ".kt", ".kts", ".java", ".js", ".ts", ".tsx", ".jsx", ".go", ".rs",
    ".c", ".h", ".cpp", ".hpp", ".sh", ".toml", ".yaml", ".yml", ".html", ".css", ".sql", ".gradle",
    ".cfg", ".ini", ".csv", ".tsv",
}
SKIP_DIRS = {".git", "node_modules", "build", "dist", ".gradle", "__pycache__", ".venv", "venv", ".idea",
             ".cache", ".mypy_cache", ".pytest_cache", "target"}
SECRET_NAMES = re.compile(r"(^\.env|\.pem$|\.key$|\.jks$|\.keystore$|^id_rsa|^local\.properties$|"
                          r"^gateway\.json$|^config\.json$|secret|credential)", re.I)
SECRET_TEXT = re.compile(
    r"AIza[0-9A-Za-z_\-]{20,}|AQ\.[0-9A-Za-z_\-]{30,}|sk-[A-Za-z0-9_\-]{20,}|gh[pousr]_[A-Za-z0-9]{30,}|"
    r"xox[abp]-[A-Za-z0-9\-]{10,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----")


def _git_files(root: Path):
    """Files git would track or could add (so .gitignore is respected), or None if root is not in a repo."""
    try:
        r = subprocess.run(["git", "-C", str(root), "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
                           capture_output=True, timeout=30)
    except (OSError, subprocess.SubprocessError):
        return None
    if r.returncode != 0:
        return None
    return [root / p for p in r.stdout.decode("utf-8", "replace").split("\0") if p]


def _walk(root: Path):
    for dirpath, dirs, files in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d not in SKIP_DIRS and not d.startswith("."))
        for f in sorted(files):
            yield Path(dirpath) / f


def _files(root: Path):
    if root.is_file():
        return [root]
    return _git_files(root) or list(_walk(root))


def _read(f: Path):
    """Returns (text, None) or (None, reason it was skipped)."""
    if f.is_symlink() or not f.is_file():
        return None, "not a regular file"
    if any(part in SKIP_DIRS for part in f.parts):
        return None, "inside a skipped folder"
    if SECRET_NAMES.search(f.name):
        return None, "name looks like a secret or settings file"
    if f.suffix.lower() not in TEXT_SUFFIXES:
        return None, "not a text or code type"
    try:
        if f.stat().st_size > MAX_BYTES:
            return None, "too large"
        data = f.read_bytes()
    except OSError:
        return None, "unreadable"
    if b"\0" in data:
        return None, "binary"
    text = data.decode("utf-8", "replace").strip()
    if not text:
        return None, "empty"
    if SECRET_TEXT.search(text):
        return None, "contains something that looks like a key"
    return text, None


def cmd_add(args) -> int:
    ui.header("Add to knowledge" + ("  (dry run, nothing is saved)" if args.dry_run else ""))
    files = chunks = 0
    skipped: dict[str, list[str]] = {}
    for raw in args.paths:
        root = Path(raw).expanduser().resolve()
        if not root.exists():
            ui.fail(f"{raw}: not found")
            continue
        for f in _files(root):
            text, why = _read(f)
            rel = f.name if root.is_file() else f"{root.name}/{f.relative_to(root)}"
            if text is None:
                skipped.setdefault(why, []).append(rel)
                continue
            files += 1
            if args.dry_run:
                chunks += len(knowledge._chunks(text))
                continue
            knowledge.delete_source(args.layer, str(f))      # replace, so edited files do not leave old chunks behind
            chunks += knowledge.add(args.layer, rel, text, source=str(f))
    verb = "would add" if args.dry_run else "added"
    ui.ok(f"{verb} {files} file(s), {chunks} chunk(s) to the {args.layer} layer")
    for why, names in sorted(skipped.items()):
        ui.info(f"skipped {len(names)}: {why}")
        if args.verbose or why.startswith(("contains", "name looks")):
            for n in names[:15]:
                ui.hint(n)
            if len(names) > 15:
                ui.hint(f"... and {len(names) - 15} more")
    return 0


def _sources(layer: str):
    with knowledge._conn() as c:
        return c.execute("SELECT source, COUNT(*) n FROM docs WHERE layer=? GROUP BY source ORDER BY source",
                         (layer,)).fetchall()


def cmd_list(args) -> int:
    ui.header("Knowledge store")
    st = knowledge.stats()
    ui.table(["Layer", "Chunks", "Sources"],
             [[l, str(v["chunks"]), str(v["sources"])] for l, v in st["layers"].items()])
    ui.info(f"{st['bytes'] // 1024} KB at {st['path']}")
    layers = [args.layer] if args.layer else list(knowledge.LAYERS)
    for layer in layers:
        rows = _sources(layer)
        if not rows or not (args.layer or args.sources):
            continue
        print()
        ui.info(f"{layer} sources")
        for r in rows[: args.limit]:
            ui.hint(f"{r['n']:>4}  {r['source'] or '(no source)'}")
        if len(rows) > args.limit:
            ui.hint(f"... and {len(rows) - args.limit} more (use --limit)")
    return 0


def cmd_remove(args) -> int:
    target = str(Path(args.path).expanduser().resolve())
    like = target.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"
    with knowledge._conn() as c:
        n = c.execute("DELETE FROM docs WHERE layer=? AND (source=? OR source LIKE ? ESCAPE '\\')",
                      (args.layer, target, like)).rowcount
    (ui.ok if n else ui.warn)(f"removed {n} chunk(s) from {args.layer} for {target}")
    return 0


def cmd_search(args) -> int:
    hits = knowledge.search(" ".join(args.query), args.layers or None, args.limit)
    if not hits:
        ui.warn("nothing matched (common words are ignored; try the words that would appear in the text)")
        return 0
    for h in hits:
        head = f"{h['score']:>6}  {h['layer']:<8} {h['title'] or h['source'] or '(untitled)'}"
        print(head)
        ui.hint(" ".join(h["text"].split())[:140])
    return 0


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="corepack.knowledge_cli", description="Manage the knowledge store")
    sub = p.add_subparsers(dest="cmd", required=True)
    a = sub.add_parser("add", help="load files or folders")
    a.add_argument("paths", nargs="+")
    a.add_argument("--layer", choices=knowledge.LAYERS, default="project")
    a.add_argument("--dry-run", action="store_true", help="show what would be added, save nothing")
    a.add_argument("-v", "--verbose", action="store_true", help="list every skipped file")
    a.set_defaults(func=cmd_add)
    ls = sub.add_parser("list", help="counts per layer, and the sources in them")
    ls.add_argument("--layer", choices=knowledge.LAYERS)
    ls.add_argument("--sources", action="store_true", help="list sources of every layer")
    ls.add_argument("--limit", type=int, default=40)
    ls.set_defaults(func=cmd_list)
    r = sub.add_parser("remove", help="remove a file, or a whole folder, that was added")
    r.add_argument("path")
    r.add_argument("--layer", choices=knowledge.LAYERS, default="project")
    r.set_defaults(func=cmd_remove)
    s = sub.add_parser("search", help="try a search, as the pet would")
    s.add_argument("query", nargs="+")
    s.add_argument("--layers", nargs="+", choices=knowledge.LAYERS)
    s.add_argument("--limit", type=int, default=5)
    s.set_defaults(func=cmd_search)
    return p


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
