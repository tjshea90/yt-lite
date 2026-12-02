#!/usr/bin/env bash
# Background autosaver. The session hooks only fire while Claude is editing; this loop also saves whatever long
# builds / scripts / half-finished edits leave behind, and keeps retrying a failed push after an interruption.
#   bash tools/autosave-loop.sh start|stop|status      (start is idempotent; SessionStart hook calls it)
cd "$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
S=.checkpoint; mkdir -p "$S"; PID="$S/autosave.pid"
running() { [ -f "$PID" ] && kill -0 "$(cat "$PID" 2>/dev/null)" 2>/dev/null; }
case "${1:-start}" in
  stop)   running && kill "$(cat "$PID")" 2>/dev/null; rm -f "$PID"; echo "autosave stopped";;
  status) running && echo "autosave running (pid $(cat "$PID"))" || echo "autosave NOT running";;
  start)
    running && { echo "autosave already running (pid $(cat "$PID"))"; exit 0; }
    INTERVAL=${AUTOSAVE_INTERVAL:-90}
    nohup setsid bash -c '
      echo $$ > "'"$PID"'"
      end=$(( $(date +%s) + 8*3600 ))                 # stops itself after 8 h; the next session restarts it
      while [ "$(date +%s)" -lt "$end" ]; do
        sleep '"$INTERVAL"'
        bash tools/checkpoint.sh --auto --force >/dev/null 2>&1
      done
      rm -f "'"$PID"'"
    ' >/dev/null 2>&1 &
    sleep 1; echo "autosave started every ${INTERVAL}s (pid $(cat "$PID" 2>/dev/null || echo ?))";;
esac
exit 0
