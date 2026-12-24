P=com.shedtv.app.dev; mkdir -p shots; cd "$(git rev-parse --show-toplevel)"; touch /tmp/streams; FAIL=0
k(){ adb shell input keyevent "$@"; sleep 1.2; }
shot(){ adb exec-out screencap -p > shots/$1.png; }
last(){ tail -1 /tmp/streams | cut -d' ' -f2; }
until_t(){ local d=$(( $(cat /tmp/T) + $1 - $(date +%s) )); echo "wait $d"; [ $d -gt 0 ] && sleep $d; }
texts(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | tr '\n' ' '; echo; }
ok(){ if [ "$2" = "$3" ]; then echo "PASS $1 ($2)"; else echo "FAIL $1: got $2 want $3"; FAIL=1; fi; }
adb install -r app/build/outputs/apk/debug/app-debug.apk
python3 .github/tmp-check/server.py & SP=$!; sleep 1
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"Test","server":"http://10.0.2.2:8123","username":"u","password":"p"}]</string><string name="activeSubscription">abc12345</string><string name="startScreen">guide</string><boolean name="autoUpdate" value="false" /><boolean name="animations" value="false" /></map>
X
adb push /tmp/matchday.xml /data/local/tmp/matchday.xml; adb shell chmod 644 /data/local/tmp/matchday.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/matchday.xml shared_prefs/matchday.xml
adb logcat -c; adb shell am start -n $P/com.matchday.tv.MainActivity; sleep 25; shot 01-guide
k 22; adb shell input keyevent --longpress 23; sleep 2; shot 02-menu; k 23; shot 03-set
k 20; k 22; adb shell input keyevent --longpress 23; sleep 2; k 23
k 20; k 22; adb shell input keyevent --longpress 23; sleep 2; k 23
k 20; k 20; k 22; adb shell input keyevent --longpress 23; sleep 2; k 23; sleep 5; shot 04-all-set
adb shell run-as $P cat shared_prefs/shedtv_reminders.xml; echo
ok "four saved" "$(adb shell run-as $P cat shared_prefs/shedtv_reminders.xml | grep -o 'Big Programme' | wc -l)" 4
adb shell am force-stop $P; adb shell am start -n $P/com.matchday.tv.MainActivity; sleep 20; shot 05-after-restart
k 20; k 20; k 20; k 23; sleep 8; shot 06-watching-4; ok "watching 4" "$(last)" 104
until_t -18; shot 07-popup; texts; ok "not switched early" "$(last)" 104
until_t 6; shot 08-switched; ok "switched to 1 by itself" "$(last)" 101
until_t 102; shot 09-popup2; k 4; shot 10-dismissed; until_t 128; ok "Back stays on 1" "$(last)" 101
until_t 220; shot 11-popup3; k 23; sleep 5; shot 12-ok; ok "OK goes to 3 early" "$(last)" 103; [ $(date +%s) -lt $(( $(cat /tmp/T) + 240 )) ] && echo "PASS before start"
until_t 335; k 3; until_t 375; adb shell am start -n $P/com.matchday.tv.MainActivity; sleep 6; shot 13-late; texts; ok "late one waits" "$(last)" 103
k 23; sleep 6; shot 14-late-ok; ok "late OK goes to 5" "$(last)" 105
adb shell run-as $P cat shared_prefs/shedtv_reminders.xml; echo
cat /tmp/streams; adb logcat -d | grep -E "FATAL|AndroidRuntime" -A15 | head -40; kill $SP
exit $FAIL
