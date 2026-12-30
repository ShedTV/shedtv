# run.sh name screen films series subs history(none|dup|one) sort
S=$1; SCR=$2; P=com.shedtv.app.dev; mkdir -p shots
echo "### $*"
adb shell getprop | grep -E 'dalvik.vm.heap(size|growthlimit)'; adb shell head -2 /proc/meminfo
pid(){ adb shell pidof $P | tr -d '\r'; }
mem(){ adb shell dumpsys meminfo $P | grep -E 'Dalvik Heap|Native Heap|TOTAL PSS|TOTAL:' | tr -s ' ' | tr '\n' '|'; echo; }
check(){ n=$(pid); if [ "$n" != "$P0" ]; then echo "RESULT $S: APP CLOSED at: $1"; done_; fi; echo "alive at: $1"; }
done_(){ adb logcat -d -b crash | head -40; adb logcat -d | grep -E 'ANR in|OutOfMemory|lowmemorykiller|am_kill|Skipped [0-9]+ frames|Throwing|Clamp target|was already used' | tail -40; kill $SP; exit 0; }
if [ "$9" = low ]; then
  adb root; sleep 3; adb wait-for-device; adb shell setprop dalvik.vm.heapgrowthlimit 128m; adb shell setprop dalvik.vm.heapsize 256m
  adb shell setprop sys.boot_completed 0; adb shell stop; sleep 2; adb shell start
  for _ in $(seq 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done; sleep 8
  adb shell getprop | grep -E 'dalvik.vm.heap(size|growthlimit)'
fi
adb install -r app-debug.apk
SUB2=""; [ "$5" = 2 ] && SUB2=',{"id":"other222","name":"Two","server":"http://10.0.2.2:8123","username":"u2","password":"p"}'
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"One","server":"http://10.0.2.2:8123","username":"u","password":"p"}$SUB2]</string><string name="activeSubscription">abc12345</string><string name="startScreen">last</string><string name="lastScreen">$SCR</string><string name="movieSort">$7</string><string name="seriesSort">$7</string><boolean name="autoUpdate" value="false" /></map>
X
e(){ if [ $SCR = movies ]; then echo "{\"kind\":\"movie\",\"id\":\"$1\",\"title\":\"T\",\"position\":\"600000\",\"duration\":\"6000000\",\"updated\":\"1\"}"; else echo "{\"kind\":\"episode\",\"id\":\"$1\",\"parentId\":\"$1\",\"title\":\"T\",\"position\":\"600000\",\"duration\":\"6000000\",\"updated\":\"1\"}"; fi; }
H='[]'; [ "$6" = one ] && H="[$(e 5),$(e 6)]"; [ "$6" = dup ] && H="[$(e 5),$(e other222:5)]"
printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"entries_abc12345\">$(echo "$H" | sed 's/"/\&quot;/g')</string></map>" > /tmp/matchday_history.xml
adb shell run-as $P mkdir -p shared_prefs
for f in matchday matchday_history; do adb push /tmp/$f.xml /data/local/tmp/$f.xml >/dev/null; adb shell chmod 644 /data/local/tmp/$f.xml; adb shell run-as $P cp /data/local/tmp/$f.xml shared_prefs/$f.xml; done
python3 .github/tmp-check/server.py $3 $4 /tmp/poster.jpg ${8:-4} & SP=$!; for _ in $(seq 60); do curl -s -o /dev/null "localhost:8123/player_api.php" && break; sleep 1; done
adb logcat -G 8M; adb logcat -c; adb shell am start -n $P/com.matchday.tv.MainActivity; sleep 4; P0=$(pid); echo "pid $P0"
[ -z "$P0" ] && { echo "RESULT $S: APP CLOSED on opening"; done_; }
for t in 10; do sleep 10; check "about ${t}s after opening $SCR"; mem; done
adb exec-out screencap -p > shots/$S-open.png
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | head -30 | tr '\n' ' '; echo
for i in $(seq 1 3); do adb shell input keyevent 20; sleep 1.5; check "category step $i"; done
for i in $(seq 1 6); do adb shell input keyevent 19; sleep 1.5; check "category back up $i"; done; mem
T(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -o 'text="[^"]*"' | grep -v '""' | sed -n '9,30p' | tr '\n' ' '; echo; }
T; adb exec-out screencap -p > shots/$S-both.png
adb shell input keyevent 22; sleep 1; adb shell input keyevent --longpress 23; sleep 2; T; adb shell input keyevent 23; sleep 2; check "removed one"; T
adb shell run-as $P cat shared_prefs/matchday_history.xml; echo
adb shell input keyevent 23; sleep 5; check "opened one"
adb shell input keyevent 4; sleep 4; check "back from details"; mem
adb exec-out screencap -p > shots/$S-end.png
echo "RESULT $S: STAYED OPEN"; done_
