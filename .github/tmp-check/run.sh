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
M=2; SPARE=; [ $S = spare ] && M=3; [ $S = other ] && SPARE=',{"id":"def67890","name":"Spare","server":"http://10.0.2.2:8123","username":"u2","password":"p"}'
cat > /tmp/foc.py <<'X'
import re,sys
want=sys.argv[1]; ns=re.findall(r'<node [^>]*>',open('/tmp/u.xml',encoding='utf8').read())
B=lambda n:list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n)[1])))
F=[B(n) for n in ns if 'focused="true"' in n]
W=[B(n) for n in ns if re.search('text="[^"]*'+re.escape(want),n)]
print('yes' if any(f[0]<=w[0] and f[1]<=w[1] and f[2]>=w[2] and f[3]>=w[3] and f[3]-f[1]<250 for f in F for w in W) else 'no')
X
# Move down a menu to the line with this text, and press OK
choose(){ local i; for i in $(seq 14); do adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; if [ "$(python3 /tmp/foc.py "$1")" = yes ]; then k 23; echo "chose $1"; return; fi; k 20; done; echo "::error::no $1"; show "lost"; texts; FAIL=1; }
state(){ curl -s localhost:8123/state; }
got(){ state | tr ' ' '\n' | grep ":$1:" | cut -d: -f3; }
adb install -r app-debug.apk
cat > /tmp/matchday.xml <<X
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="subscriptions">[{"id":"abc12345","name":"Test","server":"http://10.0.2.2:8123","username":"u","password":"p"}$SPARE]</string><string name="activeSubscription">abc12345</string><string name="startScreen">guide</string><boolean name="autoUpdate" value="false" /><boolean name="animations" value="false" /><boolean name="preview" value="false" /><boolean name="multiview" value="true" /><boolean name="recording" value="true" /><set name="menuHidden"><string>live</string><string>movies</string><string>series</string><string>search</string><string>downloads</string><string>home</string></set></map>
X
adb push /tmp/matchday.xml /data/local/tmp/matchday.xml; adb shell chmod 644 /data/local/tmp/matchday.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/matchday.xml shared_prefs/matchday.xml
python3 .github/tmp-check/server.py 360 $M & SP=$!; sleep 1
adb logcat -c; start; ready; [ $S = other ] && sleep 15
k 20; k 20; k 22; adb shell input keyevent --longpress 23; sleep 1.5; choose "Record this"; sleep 1; ok "planned" "$(count waiting)" 1
sched | grep -o "sub&quot;:&quot;[a-z0-9]*" | tr '\n' ' '; echo
k 21; k 19; k 19; adb shell input keyevent --longpress 23; sleep 1.5; choose "Watch in Multiview"; sleep 4; show picker; k 20; k 23; sleep 12; show multi; texts; state; echo
ok "two channels playing" "$(state | tr ' ' '\n' | grep -c '^u:10')" 2
W1=$(state | tr ' ' '\n' | cut -d: -f2 | sort | tr '\n' ' '); echo "watching $W1"
until_t -121; : > /tmp/said; for i in $(seq 8); do shot rec$i; texts | grep -o 'text="[^"]*Recording[^"]*"' >> /tmp/said; done
sort -u /tmp/said
adb shell true; for i in 2 4; do ffmpeg -loglevel error -y -i shots/$S-rec$i.png -vf scale=1100:-1 -q:v 5 /tmp/o.jpg; echo "IMG rec$i $(base64 -w0 /tmp/o.jpg)"; done
ok "recording" "$(count recording)" 1
sleep 35; state; echo; A=$(got 103); sleep 15; B=$(got 103); state; echo; ok "recording still being sent" "$([ "${B:-0}" -gt "${A:-0}" ] && echo yes || echo no)" yes
X=$(bytes); sleep 10; Y=$(bytes); echo "bytes $X $Y"; ok "file growing" "$([ "${Y:-0}" -gt "${X:-0}" ] && echo yes || echo no)" yes
ok "no spare connection said" "$(grep -c "have a spare connection" /tmp/said | sed 's/^[1-9].*/yes/;s/^0$/no/')" $([ $S = full ] && echo yes || echo no)
if [ $S != full ]; then ok "nothing cut off" "$(grep -c CUT /tmp/streams)" 0; ok "all three running" "$(state | wc -w)" 3; fi
[ $S = other ] && ok "recorded from the spare subscription" "$(grep -c 'OPEN u2 103' /tmp/streams)" 1
show end; texts
if [ $S = full ]; then sleep 60; texts; sleep 60; texts; sleep 40; show late; texts; state; echo; ok "recording never cut off" "$(grep -c "CUT u 103" /tmp/streams)" 0; ok "nothing cut off" "$(grep -c CUT /tmp/streams)" 0; echo "parts"; adb shell "ls -l $R/*"; fi
cat /tmp/streams; adb logcat -d | grep -E "FATAL EXCEPTION" -A12 | head -40; kill $SP
exit $FAIL
