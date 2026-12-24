S=$1; P=com.shedtv.app.dev; mkdir -p shots; : > /tmp/streams; FAIL=0
R=/data/media/0/Android/data/$P/files/recordings
adb root; sleep 3; adb wait-for-device
k(){ adb shell input keyevent "$@"; sleep 1.2; }
shot(){ adb exec-out screencap -p > shots/$S-$1.png; }
show(){ shot $1; ffmpeg -loglevel error -y -i shots/$S-$1.png -vf scale=1100:-1 -q:v 5 /tmp/o.jpg; echo "IMG $1 $(base64 -w0 /tmp/o.jpg)"; }
diag(){ echo "DIAG $(date +%T) $(sched | grep -o 'status&quot;[^,]*,*[^,]*' | head -3 | tr '\n' ' ')"; adb shell dumpsys alarm | grep -A3 "RTC.*$P" | head -5; adb logcat -d | grep -aE "Start proc.*shedtv|shedtv.*(died|kill|Kill)|AndroidRuntime.*(shedtv|Exception)|BOOT_COMPLETED.*shedtv" | tail -8 | cut -c1-200; adb shell "ls -lR $R; df -h /data | tail -1" | head -12; }
until_t(){ local d=$(( $(cat /tmp/T) + $1 - $(date +%s) )); echo "wait $d until T$1"; if [ $d -gt 0 ]; then sleep $d; fi; }
texts(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | tr '\n' ' '; echo; }
ok(){ if [ "$2" = "$3" ]; then echo "PASS $1 ($2)"; else echo "::error::FAIL $S $1: got $2 want $3"; FAIL=1; fi; }
sched(){ adb shell run-as $P cat shared_prefs/shedtv_schedule.xml; }
count(){ sched | grep -o "status&quot;:&quot;$1" | wc -l; }
bytes(){ adb shell "run-as $P sh -c 'cat /storage/emulated/0/Android/data/$P/files/recordings/*/*.ts | wc -c'" 2>/dev/null | tr -d '\r '; }
running(){ [ -n "$(adb shell pidof $P)" ] && echo yes || echo no; }
start(){ adb shell am start -n $P/com.matchday.tv.MainActivity >/dev/null; }
ready(){ for _ in $(seq 25); do texts | grep -q "Big Programme 1" && break; sleep 1; done; sleep 2; }
adb install -r app-debug.apk
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"Test","server":"http://10.0.2.2:8123","username":"u","password":"p"}]</string><string name="activeSubscription">abc12345</string><string name="startScreen">guide</string><boolean name="autoUpdate" value="false" /><boolean name="animations" value="false" /><boolean name="preview" value="false" /><boolean name="recording" value="true" /><set name="menuHidden"><string>live</string><string>movies</string><string>series</string><string>search</string><string>downloads</string><string>home</string></set></map>
X
adb push /tmp/matchday.xml /data/local/tmp/matchday.xml; adb shell chmod 644 /data/local/tmp/matchday.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/matchday.xml shared_prefs/matchday.xml
L=300; [ $S = screens ] && L=2400
python3 .github/tmp-check/server.py $L & SP=$!; sleep 1
adb logcat -c; start; ready; shot guide
k 22; adb shell input keyevent --longpress 23; sleep 1.5; show menu; texts
if [ $S = screens ]; then
  k 23; shot recordset; texts; ok "one planned" "$(count waiting)" 1
  # Overlap on a one-connection subscription
  k 20; adb shell input keyevent --longpress 23; sleep 1.5; k 23; shot clash; ok "two planned" "$(count waiting)" 2
  # Every episode of channel 3's show: today's, then five more, without the repeat of episode 6
  k 20; adb shell input keyevent --longpress 23; sleep 1.5; k 20; k 23; sleep 2; show series; texts; sleep 3
  ok "series: six episodes, not the repeat" "$(count waiting)" 8
  adb shell am force-stop $P; start; ready; shot restarted; ok "still there after a restart" "$(count waiting)" 8
  adb shell am force-stop $P
  adb shell run-as $P sed -i "'s|</map>|<set name=\"menuHidden\"><string>live</string><string>movies</string><string>series</string><string>search</string><string>downloads</string><string>home</string></set></map>|'" shared_prefs/matchday.xml
  start; ready; k 21; sleep 1; k 21; k 20; k 23; sleep 2; show recorded; texts; k 22; k 23; sleep 1; show upcoming; texts; k 22; k 23; sleep 1; show rules; texts
else
  k 20; k 23; shot recordset; ok "planned" "$(count waiting)" 1
  k 3; sleep 3; adb shell am kill $P; sleep 2; ok "app closed" "$(running)" no
  if [ $S = closed ]; then adb shell input keyevent 223; adb shell dumpsys battery unplug; adb shell dumpsys deviceidle force-idle; fi
  adb shell dumpsys alarm | grep -A3 "$P" | head -8
  until_t -128; ok "nothing yet" "$(wc -l < /tmp/streams)" 0
  if [ $S = reboot ]; then
    adb reboot; sleep 15; adb wait-for-device; until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done; date +%s; diag; adb root; sleep 3; adb wait-for-device; for i in $(seq 24); do [ "$(count recording)" = 1 ] && break; sleep 10; done; diag
  else until_t -90; fi
  date +%s; cat /tmp/streams; A=$(bytes); sleep 12; B=$(bytes); echo "bytes $A $B"
  ok "recording" "$(count recording)" 1
  [ "$(adb shell getprop ro.build.version.sdk | tr -d "\r")" -lt 30 ] && ok "growing" "$([ "${B:-0}" -gt "${A:-0}" ] && echo yes || echo no)" yes
  adb shell dumpsys activity services $P | grep -E 'isForeground|ServiceRecord' | head
  if [ $S = closed ]; then
    # Cut off by the system: picked up again by itself (the check-up alarm is ten minutes off, so open the app instead)
    adb shell "run-as $P sh -c 'kill -9 \$(pidof $P)'"; sleep 1; ok "killed" "$(running)" no; sleep 2; adb shell input keyevent 224; start; sleep 25; ok "carries on after a crash" "$(count recording)" 1
    k 21; k 21; k 20; k 23; sleep 2; texts; C=$(texts | grep -oE '[0-9]+ MB' | head -1); sleep 25; D=$(texts | grep -oE '[0-9]+ MB' | head -1); show after; echo "sizes $C, $D"
    ok "size on screen grows" "$([ "${D%% *}" -gt "${C%% *}" ] && echo yes || echo no)" yes
  fi
fi
cat /tmp/streams; adb logcat -d | grep -E "FATAL EXCEPTION|ForegroundServiceStart|not allowed" -A12 | head -60; kill $SP
exit $FAIL
