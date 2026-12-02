#!/usr/bin/env bash
# Cold-resume report. Runs automatically at session start (SessionStart hook) and by hand.
#   bash tools/resume.sh          full report
#   bash tools/resume.sh --brief  compact (used by the hook)
cd "$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
brief=0; [ "${1:-}" = "--brief" ] && brief=1
echo "=== YT-LITE RESUME REPORT ($(date -u +%FT%TZ)) ==="
echo "Branch: $(git branch --show-current)  HEAD: $(git log -1 --format='%h %s' 2>/dev/null)"
if git remote get-url origin >/dev/null 2>&1; then
  echo "Remote: $(git remote get-url origin | sed 's#//[^@]*@#//#')"
  git fetch -q origin 2>/dev/null
  ahead=$(git rev-list --count '@{u}..' 2>/dev/null || echo "?")
  echo "Unpushed commits: $ahead   (if >0 run: bash tools/checkpoint.sh \"sync\")"
else
  echo "!! NO GIT REMOTE: work exists only in this container. add_repo tjshea90/yt-lite (or tjshea90/tubehaus-go if the rename is not done yet; push access) then:"
  echo "   git remote add origin https://github.com/tjshea90/yt-lite && git push -u origin HEAD"
fi
[ -f .checkpoint/push_status ] && echo "Last push: $(cat .checkpoint/push_status)"
[ -s .checkpoint/trailers ] || echo "Commit trailers: not set for this session -> checkpoints get a generic co-author line. Write the trailers your system reminder gives (Co-Authored-By..., Claude-Session...) to .checkpoint/trailers."
n=$(git status --porcelain | wc -l); echo "Uncommitted files: $n"
bash tools/autosave-loop.sh start 2>/dev/null | head -1
echo; echo "--- Recent commits ---"; git log --oneline -n $([ $brief = 1 ] && echo 8 || echo 20) 2>/dev/null
echo; echo "--- HANDOFF.md: status + exact next steps ---"
awk '/^## (Status|NEXT STEPS)/{p=1} /^## /{ if(!($0 ~ /^## (Status|NEXT STEPS)/)) p=0 } p' HANDOFF.md 2>/dev/null
[ $brief = 1 ] && { echo; echo "Read CLAUDE.md + HANDOFF.md fully before editing. Build check: ./gradlew :android:assembleRelease"; exit 0; }
echo; echo "--- Full HANDOFF.md ---"; cat HANDOFF.md 2>/dev/null
