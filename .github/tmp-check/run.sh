# run.sh name set screen mode seed startScreen
S=$1; SCR=$3; MODE=$4; SEED=$5; P=com.shedtv.app.dev; mkdir -p shots; echo "### $*"
pid(){ adb shell pidof $P | tr -d '\r'; }
top(){ adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity|topResumedActivity' | tr -d '\r'; }
T(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | sed -n "$1" | cut -c1-200 | tr '\n' ' '; echo; }
adb install -r app-debug.apk
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"One","server":"http://10.0.2.2:8123","username":"u","password":"p"}]</string><string name="activeSubscription">abc12345</string><string name="startScreen">last</string><string name="lastScreen">$SCR</string><boolean name="autoUpdate" value="false" /></map>
X
adb push /tmp/matchday.xml /data/local/tmp/matchday.xml; adb shell chmod 644 /data/local/tmp/matchday.xml; adb shell run-as $P mkdir -p shared_prefs
fresh(){ adb shell am force-stop $P; adb shell run-as $P cp /data/local/tmp/matchday.xml shared_prefs/matchday.xml; adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; sleep 6; P0=$(pid); }
python3 .github/tmp-check/server.py /tmp/img $2 & SP=$!; sleep 2
adb logcat -G 8M; adb logcat -c; CR=0
crashed(){ [ "$(pid)" = "$P0" ] && return 1; CR=$((CR+1)); echo "CRASH after: $1"; adb logcat -d -b crash | grep -vE '^-----' | tail -45 | head -30; adb logcat -b crash -c; return 0; }
fresh; T '9,30p'
if [ $MODE = back ]; then
  for w in movies series live guide; do sed "s/lastScreen\">[a-z]*/lastScreen\">$w/" /tmp/matchday.xml > /tmp/m2.xml; adb push /tmp/m2.xml /data/local/tmp/matchday.xml >/dev/null; fresh
    adb shell input keyevent 4; sleep 3; echo "$w, one Back: $(top)"; T '1,14p'; adb shell input keyevent 4; sleep 3; echo "$w, second Back: $(top)"; done
  adb push /tmp/matchday.xml /data/local/tmp/matchday.xml >/dev/null; fresh; adb shell input keyevent 20 20; sleep 2; adb shell am crash $P; sleep 3
  adb shell am force-stop $P; adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; sleep 7; echo NOTE after crash; T '1,60p'; adb exec-out screencap -p > shots/note.png
  adb shell input keyevent 20 20 23; sleep 2; echo "after OK"; T '1,14p'
  adb root; sleep 3; adb wait-for-device; adb shell kill -9 $(pid); sleep 2; adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; sleep 7; echo NOTE after kill; T '1,60p'
  adb shell input keyevent 23; sleep 1; adb shell input keyevent 3; sleep 2; adb shell kill -9 $(pid); sleep 1; adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; sleep 7; echo "no note expected after a background kill"; T '1,14p'
  convert shots/note.png -resize 960x -quality 45 /tmp/note.jpg; echo B64START; base64 -w 3000 /tmp/note.jpg; echo B64END
elif [ $MODE = walk ]; then
  # walk down every category; on each, into the posters, down some rows, back out
  i=0; for _ in $(seq ${6:-0}); do adb shell input keyevent 20; done; sleep 1
  while [ $i -lt 28 ]; do
    adb shell input keyevent 20; sleep .9
    if [ $((i%2)) = 0 ]; then adb shell input keyevent 22 20 20 20 20; sleep .4; adb shell input keyevent 21 21 21 21 21 21 21; sleep .3; adb shell input keyevent 22; sleep .2; fi
    if crashed "step $i"; then fresh; adb shell input keyevent 23; k=""; for _ in $(seq $((i+2+${6:-0}))); do k="$k 20"; done; adb shell input keyevent $k; sleep 1; crashed "returning past step $i" && fresh; fi
    [ $((i%10)) = 0 ] && T '9,24p'
    i=$((i+1)); done
else
  R="22 20 20 20 20 20 20 20 20 19 21 21 21 21 21 21 21 20 22 20 20 20 21 21 21 21 21 21 19"
  for r in $(seq 1 6); do
    adb shell monkey -p $P -s $((SEED*100+r)) --pct-touch 0 --pct-motion 0 --pct-trackball 0 --pct-syskeys 0 --pct-appswitch 0 --pct-anyevent 0 --pct-flip 0 --pct-pinchzoom 0 --pct-rotation 0 --pct-nav 94 --pct-majornav 6 --throttle 35 --ignore-crashes --ignore-timeouts 900 2>&1 | grep -E 'CRASH|NOT RESP|Events inj|// (Short|Long)|aborted' | head -8
    crashed "monkey round $r"; fresh; adb shell input keyevent 23; adb shell input keyevent $R; crashed "burst $r" && fresh
  done; T '1,24p'
fi
echo "RESULT $S: crashes=$CR"; adb logcat -d | grep -E 'ANR in' | sort | uniq -c | head; kill $SP; exit 0
