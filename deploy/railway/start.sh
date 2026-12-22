#!/bin/sh
set -eu
mkdir -p "${OPENJARVIS_HOME:-/data/ultron}"
chown -R ultron "${OPENJARVIS_HOME:-/data/ultron}"
gosu ultron ollama serve &
engine=$!
api=""
cleanup() {
  kill "$engine" 2>/dev/null || true
  if [ -n "$api" ]; then kill "$api" 2>/dev/null || true; fi
}
trap cleanup EXIT
trap 'exit 143' TERM INT
gosu ultron python /app/warmup.py
gosu ultron python -m uvicorn railway_app:app --host 0.0.0.0 --port "${PORT:-8000}" --no-access-log &
api=$!
while kill -0 "$engine" 2>/dev/null && kill -0 "$api" 2>/dev/null; do sleep 2; done
exit 1
