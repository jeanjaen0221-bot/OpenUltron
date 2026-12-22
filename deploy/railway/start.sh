#!/bin/sh
set -eu
mkdir -p "${OPENJARVIS_HOME:-/data/ultron}"
chown -R ultron "${OPENJARVIS_HOME:-/data/ultron}"
exec gosu ultron python -m uvicorn railway_app:app --host 0.0.0.0 --port "${PORT:-8000}" --no-access-log
