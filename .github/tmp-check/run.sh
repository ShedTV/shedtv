S=$1; P=com.shedtv.app.dev; mkdir -p shots; : > /tmp/streams; FAIL=0
k(){ adb shell input keyevent "$@"; sleep 1.2; }
shot(){ adb exec-out screencap -p > shots/$S-$1.png; }
last(){ tail -1 /tmp/streams | cut -d' ' -f2; }
until_t(){ local d=$(( $(cat /tmp/T) + $1 - $(date +%s) )); echo "wait $d until T$1"; if [ $d -gt 0 ]; then sleep $d; fi; }
texts(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | tr '\n' ' '; echo; }
ok(){ if [ "$2" = "$3" ]; then echo "PASS $1 ($2)"; else echo "FAIL $1: got $2 want $3"; FAIL=1; fi; }
prefs(){ adb shell run-as $P cat shared_prefs/shedtv_reminders.xml; }
start(){ adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; }
ready(){ for _ in $(seq 20); do texts | grep -q "Big Programme 1" && break; sleep 1; done; sleep 2; }
remind(){ k 22; adb shell input keyevent --longpress 23; sleep 1.5; shot "menu$1"; k 23; }
adb install -r app-debug.apk
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"Test","server":"http://10.0.2.2:8123","username":"u","password":"p"}]</string><string name="activeSubscription">abc12345</string><string name="startScreen">guide</string><boolean name="autoUpdate" value="false" /><boolean name="animations" value="false" /></map>
X
adb push /tmp/matchday.xml /data/local/tmp/matchday.xml; adb shell chmod 644 /data/local/tmp/matchday.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/matchday.xml shared_prefs/matchday.xml
case $S in auto) L=150;; *) L=110;; esac
python3 .github/tmp-check/server.py $L & SP=$!; sleep 1
adb logcat -c; start; ready; shot guide
remind 1; shot set
if [ $S = buttons ]; then k 20; remind 2; k 19; fi
N=1; if [ $S = buttons ]; then N=2; fi
ok "saved" "$(prefs | grep -o 'Big Programme' | wc -l)" $N
if [ $S = auto ]; then adb shell am force-stop $P; start; ready; shot after-restart; fi
k 20; k 20; k 20; k 23; sleep 5; shot watching4; ok "watching 4" "$(last)" 104
if [ $S = late ]; then
  k 3; until_t 8; start; sleep 5; shot popup; texts; ok "late one waits" "$(last)" 104
  k 23; sleep 5; shot after-ok; ok "OK switches" "$(last)" 101
else
  until_t -18; shot popup; texts; ok "not switched early" "$(last)" 104
  if [ $S = auto ]; then until_t 6; shot switched; ok "switches by itself" "$(last)" 101
  else
    k 4; shot dismissed; until_t 8; ok "Back stays" "$(last)" 104
    until_t 42; shot popup2; k 23; sleep 5; shot after-ok; ok "OK switches early" "$(last)" 102
    if [ $(date +%s) -lt $(( $(cat /tmp/T) + 60 )) ]; then echo "PASS was before the start"; else echo "note: finished after the start"; fi
  fi
fi
ok "none left" "$(prefs | grep -o 'Big Programme' | wc -l)" 0
cat /tmp/streams; adb logcat -d | grep -E "FATAL EXCEPTION" -A15 | head -40; kill $SP
exit $FAIL
