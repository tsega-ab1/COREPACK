#!/usr/bin/env bash
set -e

T=~/.config/freefall-token

[ -f "$T" ] || python3 -c \
  'import secrets; print(secrets.token_hex(32))' > "$T"

chmod 600 "$T"

export FREEFALL_OWNER_TOKEN=$(cat "$T")
export GEMINI_API_KEY=${GEMINI_API_KEY:?Set GEMINI_API_KEY first}

adb reverse tcp:8765 tcp:8765

cd ~/freefall

exec .venv/bin/freefall serve \
  --provider gemini:gemini-2.5-flash \
  --decider local
