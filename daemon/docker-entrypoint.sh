#!/bin/sh
# Runs `rc supervise` (daemon + admin portal + tunnel) and shows its log on stdout so `docker logs` works.
set -eu

LOG="$RC_HOME/daemon.log"
# A pid file from a previous container can name a pid that now belongs to another process.
rm -f "$RC_HOME/supervise.pid"
touch "$LOG"

node /app/bin/rc.ts supervise &
SUP=$!
tail -n 0 -F "$LOG" &
TAIL=$!

stop() {
  kill "$SUP" 2>/dev/null || true
  wait "$SUP" 2>/dev/null || true
  kill "$TAIL" 2>/dev/null || true
  exit 0
}
trap stop TERM INT

CODE=0
wait "$SUP" || CODE=$?
kill "$TAIL" 2>/dev/null || true
exit "$CODE"
