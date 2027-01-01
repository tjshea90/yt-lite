#!/bin/bash
set -u
P=io.github.tjshea90.ytlite; export PATH=$ANDROID_HOME/platform-tools:$PATH
bash kit/.m39/media.sh > /dev/null; (python3 kit/.m39/serve.py media &) ; 
adb wait-for-device; until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
adb reverse tcp:8099 tcp:8099; adb install -g -r app-debug.apk | tail -1; adb logcat -c; adb logcat -G 4M
adb shell am start -W -n $P/app.ytlite.android.Probe | grep -E "Status|Error"
for i in $(seq 1 130); do sleep 5; adb logcat -d -s PROBE:I | grep -q DONE && break; [ $i = 20 ] && adb exec-out screencap -p > shot.png; done
adb logcat -d -s PROBE:I | sed -E 's/^.*PROBE *: //'
echo "== trouble"; adb logcat -d | grep -E "FATAL|E AndroidRuntime|ANR in $P" | head -30
true
