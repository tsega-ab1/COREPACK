#!/usr/bin/env python3
"""A read-only tool server (MCP over stdio) that lets the pet search the knowledge store itself.

The automatic lookup in chat uses the user's words as typed. With this tool the pet can search again with
better words, for example an exact function name it saw in a first result.
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from corepack import knowledge  # noqa: E402

TOOLS = [{
    "name": "search_knowledge",
    "description": (
        "Search the user's stored knowledge: their project code and docs, notes and saved web results. "
        "It matches words, not meaning, so use the exact names that would appear in the text "
        "(a function, class or file name, or a distinctive term) and search again with different words "
        "if the first search misses. Returns the best matching passages with where they came from."),
    "inputSchema": {
        "type": "object",
        "properties": {
            "query": {"type": "string", "description": "Words or exact names to look for."},
            "layers": {"type": "array", "items": {"type": "string", "enum": list(knowledge.LAYERS)},
                       "description": "Optional: only these layers (core, project, memory, dynamic)."},
            "limit": {"type": "integer", "description": "How many passages, 1 to 6 (default 4)."},
        },
        "required": ["query"],
    },
}]


def _result(id_, result):
    return {"jsonrpc": "2.0", "id": id_, "result": result}


def _error(id_, code, message):
    return {"jsonrpc": "2.0", "id": id_, "error": {"code": code, "message": message}}


def _reply(id_, text, is_error=False):
    return _result(id_, {"content": [{"type": "text", "text": text}], "isError": is_error})


def _search(id_, args):
    query = args.get("query")
    if not isinstance(query, str) or not query.strip():
        return _reply(id_, "Give a non-empty query.", True)
    layers = args.get("layers")
    if layers is not None and not isinstance(layers, list):
        return _reply(id_, "layers must be a list.", True)
    try:
        limit = max(1, min(int(args.get("limit", 4)), 6))
    except (TypeError, ValueError):
        limit = 4
    try:
        hits = knowledge.search(query[:500], layers or None, limit)
    except Exception as e:  # noqa: BLE001 - report it to the model instead of crashing the server
        return _reply(id_, f"The knowledge store could not be searched: {e}", True)
    if not hits:
        return _reply(id_, "Nothing stored matched. Try the exact names that would appear in the text.")
    parts = []
    for h in hits:
        tag = h["layer"] + (": " + h["title"] if h["title"] else "") + (" (" + h["source"] + ")" if h["source"] else "")
        parts.append(f"[{tag}]\n{h['text'][:600]}")
    return _reply(id_, "\n\n".join(parts))


def handle(msg):
    method, id_ = msg.get("method"), msg.get("id")
    params = msg.get("params") if isinstance(msg.get("params"), dict) else {}
    if method == "initialize":
        return _result(id_, {"protocolVersion": params.get("protocolVersion") or "2024-11-05",
                             "capabilities": {"tools": {}},
                             "serverInfo": {"name": "corepack-knowledge", "version": "0.1"}})
    if method == "ping":
        return _result(id_, {})
    if method == "tools/list":
        return _result(id_, {"tools": TOOLS})
    if method == "tools/call":
        if params.get("name") != "search_knowledge":
            return _error(id_, -32602, "Unknown tool")
        args = params.get("arguments")
        return _search(id_, args if isinstance(args, dict) else {})
    if id_ is None:
        return None                                  # a notification: no reply
    return _error(id_, -32601, "Method not found")


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            continue
        if not isinstance(msg, dict):
            continue
        out = handle(msg)
        if out is not None:
            sys.stdout.write(json.dumps(out) + "\n")
            sys.stdout.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
