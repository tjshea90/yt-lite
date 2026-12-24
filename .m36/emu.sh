#!/bin/bash
# Android 10 (API 29): Android's own reader and player on the old and the new file; then the app mends a download of 1.20.1 and plays it. No network.
set -u
S=$ANDROID_HOME; P=io.github.tjshea90.ytlite; T=$S/platforms/android-29/android.jar
export PATH=$S/platform-tools:$S/emulator:$PATH
mkdir -p out/shots; cd out
KT=$(find ~/.gradle/caches -name 'kotlin-stdlib-2.2.0.jar' | head -1)
CL=../android/build/tmp/kotlin-classes/debug
ffmpeg -v error -y -f lavfi -i testsrc2=s=640x360:r=30:d=40 -c:v libx264 -preset veryfast -crf 30 -g 150 -keyint_min 150 -sc_threshold 0 -bf 2 -pix_fmt yuv420p -an -movflags +frag_keyframe+empty_moov+default_base_moof v.mp4
ffmpeg -v error -y -f lavfi -i sine=440:d=40 -c:a aac -b:a 128k -ac 2 -ar 44100 -vn -movflags +empty_moov+default_base_moof -frag_duration 10000000 a.m4a
ffmpeg -v error -y -f lavfi -i testsrc2=s=640x360:r=30:d=40 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 600k -g 150 -keyint_min 150 -an -cluster_time_limit 5100 -cluster_size_limit 50000000 v.webm
ffmpeg -v error -y -f lavfi -i sine=440:d=40 -c:a libopus -b:a 96k -ac 2 -vn -cluster_time_limit 10000 -cluster_size_limit 50000000 a.webm
java -cp "$CL:$KT" ../.m36/Join.java v.mp4 a.m4a v.webm a.webm || exit 1
BT=$(ls -d $S/build-tools/* | sort -V | tail -1)
mkdir -p cls && javac -nowarn -source 8 -target 8 -bootclasspath "$T:$BT/core-lambda-stubs.jar" -d cls ../.m36/Check.java 2>&1 | grep -v "warning\|^Note"
$BT/d8 --min-api 29 --lib "$T" --output check.zip cls/*.class
adb wait-for-device; until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
adb shell svc wifi disable; adb shell svc data disable; adb shell settings put global airplane_mode_on 1
echo "Android $(adb shell getprop ro.build.version.release) $(adb shell getprop ro.product.cpu.abi)"
adb push check.zip /data/local/tmp/check.zip > /dev/null
for f in old.mp4 new.mp4 old.webm new.webm; do adb push $f /sdcard/$f > /dev/null; done
chk() { adb shell "CLASSPATH=/data/local/tmp/check.zip timeout 70 app_process /system/bin Check $*" 2>&1 | grep -v "^WARNING"; }
for f in old.mp4 new.mp4 old.webm new.webm; do echo "== $f"; chk read /sdcard/$f; chk play /sdcard/$f 44; chk play /sdcard/$f 25 15; done
echo "== the app"
ID=abcdefghijk; M=/storage/emulated/0/Movies
adb install -g -r ../app-debug.apk | tail -1
adb shell "mkdir -p $M/$ID $M/holidays-22; echo mine > '$M/My holiday.mp4'; echo mine > $M/holidays-22/beach.mp4; touch $M/$ID/.seekable"
adb push old.mp4 $M/$ID/$ID.mp4 > /dev/null
N=$(stat -c %s old.mp4)
adb shell "run-as $P mkdir -p files/ytlite/offline"
echo "{\"items\":{\"$ID\":{\"id\":\"$ID\",\"title\":\"Test: a video / one\",\"author\":\"Someone\",\"channelId\":\"c\",\"lengthSec\":40,\"video\":{\"itag\":134,\"mime\":\"video/mp4\",\"codecs\":\"avc1.4d401e\",\"width\":640,\"height\":360,\"fps\":30,\"size\":$N,\"init\":[0,700],\"index\":[701,900],\"file\":\"$ID/$ID.mp4\"},\"audio\":{\"itag\":140,\"mime\":\"audio/mp4\",\"codecs\":\"mp4a.40.2\",\"size\":$N,\"file\":\"$ID/$ID.mp4\"},\"at\":1700000000}}}" | adb shell "run-as $P sh -c 'cat > files/ytlite/offline/index.json'"
echo "{\"offlineDir\":\"$M\",\"checkUpdates\":false}" | adb shell "run-as $P sh -c 'cat > files/ytlite/settings.json'"
adb logcat -c
shot() { adb exec-out screencap -p > shots/$1.png; ffmpeg -v error -y -i shots/$1.png -vf scale=300:-1 -q:v 7 shots/$1.jpg; echo "SHOT $1 $(base64 -w0 shots/$1.jpg)"; }
where() { adb shell dumpsys media_session | grep -E "state=PlaybackState" | head -2 | sed -E 's/, updated=.*//'; }
adb shell am start -W -n $P/app.ytlite.android.MainActivity | grep -E "Status|TotalTime"
for i in $(seq 1 60); do adb shell ls "$M" | grep -q "Test a video one.mp4" && break; sleep 1; done
echo "after $i s:"; shot start
sleep 3
adb shell "ls -laR $M; ls -laR /sdcard/Android/data/$P/files"
adb shell "run-as $P cat files/ytlite/offline/index.json"; echo
adb pull "$M/Test a video one.mp4" mended.mp4 | tail -1
cmp mended.mp4 new.mp4 && echo "the mended file is the same as a new download's"
echo "== the media list"; adb shell content query --uri content://media/external/video/media --projection _data:duration:title
echo "== the mended file in Android's player"; chk play "'$M/Test a video one.mp4'" 12
echo "== played in the app"
adb shell am start -W -a android.intent.action.VIEW -d "https://youtu.be/$ID" $P | grep Status
sleep 9; shot play1; where; sleep 4; shot play2; where
adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 2; where
adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 1
adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD; sleep 2; where; shot seek1
adb shell input keyevent KEYCODE_MEDIA_REWIND; sleep 2; where; shot seek2
adb shell am start -W -n $P/app.ytlite.android.MainActivity > /dev/null; adb shell uiautomator dump /sdcard/u.xml > /dev/null; adb pull /sdcard/u.xml shots/u.xml > /dev/null
echo "== the Downloads page"
dump() { adb shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1; adb pull /sdcard/u.xml u.xml > /dev/null 2>&1; }
tap() { dump; python3 -I ../.m36/tap.py u.xml "$1" | { read -r x y && [ -n "$x" ] && adb shell input tap $x $y && echo "tapped $1 at $x $y"; }; sleep 2; }
adb shell input keyevent KEYCODE_BACK; sleep 2; dump; python3 -I ../.m36/tap.py u.xml
for t in You Library Downloads; do tap "$t"; done; dump; python3 -I ../.m36/tap.py u.xml; shot downloads
echo "== trouble in the app's log"; adb logcat -d | grep -E "FATAL|E AndroidRuntime|ANR in $P|not made plain" | head -20
true
