#!/usr/bin/env bash
# Checkpoint ladder -- assume Claude can be cut off at ANY moment (usage limit, crash, container reclaimed).
#   tools/checkpoint.sh "message"            commit everything + push (retries)         [L2 manual]
#   tools/checkpoint.sh --auto               throttled WIP commit + background push     [L0 every edit hook]
#   tools/checkpoint.sh --auto --force       WIP commit + push now, no throttle         [L1 end-of-turn hook, autosave loop]
#   tools/checkpoint.sh --tag NAME "message" milestone: commit + annotated tag + push   [L3 milestone]
# Never fails the caller (hooks must not block work). State lives in .checkpoint/ (untracked).
# A commit whose message starts with "milestone(NAME):" makes CI publish a GitHub Release with the APK
# (tag pushes are refused (403) by the cloud git proxy, so releases are created server-side by CI).
set -u
cd "$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
S=.checkpoint; mkdir -p "$S"
THROTTLE=${CHECKPOINT_THROTTLE:-90}
auto=0; force=0; tag=""; msg=""
while [ $# -gt 0 ]; do
  case "$1" in
    --auto) auto=1;; --force) force=1;; --tag) tag="${2:-}"; shift;;
    *) msg="$1";;
  esac; shift
done
now=$(date +%s)

have_remote() { git remote get-url origin >/dev/null 2>&1; }

push_now() {
  have_remote || { echo "NO_REMOTE $(date -u +%FT%TZ)" > "$S/push_status"; return 1; }
  local d=2
  for i in 1 2 3 4; do
    if git -c push.negotiate=true push -u origin HEAD >/dev/null 2>&1; then
      [ -n "$tag" ] && git push origin "$tag" >/dev/null 2>&1
      echo "OK $(git rev-parse --short HEAD) $(date -u +%FT%TZ)" > "$S/push_status"; return 0
    fi
    sleep $d; d=$((d*2))
  done
  echo "FAILED $(git rev-parse --short HEAD) $(date -u +%FT%TZ)" > "$S/push_status"; return 1
}

if [ $auto -eq 1 ] && [ $force -eq 0 ]; then
  last=$(cat "$S/last_auto" 2>/dev/null || echo 0)
  [ $((now-last)) -lt "$THROTTLE" ] && exit 0
fi

git add -A >/dev/null 2>&1
if git diff --cached --quiet; then
  # nothing new to commit, but retry an earlier failed/pending push
  if [ $auto -eq 1 ] && have_remote && { [ -n "$(git log '@{u}..' --oneline 2>/dev/null)" ] || [ ! -f "$S/push_status" ]; }; then
    ( push_now ) >/dev/null 2>&1 &
  fi
  exit 0
fi

echo "$now" > "$S/last_auto"
if [ $auto -eq 1 ]; then
  git commit -q -m "wip: autosave $(date -u +%FT%TZ)" >/dev/null 2>&1
else
  case "$tag" in "") :;; *) case "$msg" in milestone\(*) :;; *) msg="milestone($tag): ${msg:-milestone}";; esac;; esac
  # The trailers are THIS session's own: the system reminder gives them; write them once per session to .checkpoint/trailers
  # (untracked) and every checkpoint uses them. Without that file: a generic co-author line (+ the session line when CLAUDE_SESSION_URL is set).
  TRAILERS=$(cat "$S/trailers" 2>/dev/null)
  [ -z "$TRAILERS" ] && TRAILERS="Co-Authored-By: Claude <noreply@anthropic.com>${CLAUDE_SESSION_URL:+
Claude-Session: $CLAUDE_SESSION_URL}"
  git commit -q -m "${msg:-checkpoint}

$TRAILERS" >/dev/null 2>&1
fi
[ -n "$tag" ] && git tag -f -a "$tag" -m "${msg:-milestone $tag}" >/dev/null 2>&1

if [ $auto -eq 1 ]; then ( push_now ) >/dev/null 2>&1 &   # don't slow the editor down
else
  push_now && echo "checkpoint pushed: $(git log -1 --format='%h %s')" \
           || echo "checkpoint committed LOCALLY ONLY ($(cat $S/push_status)) - not safe on GitHub yet" >&2
fi
exit 0
