import json, os, re, subprocess, time, html
PKG = "com.shedtv.app.dev"
os.makedirs("shots", exist_ok=True)
def sh(*a, **k): return subprocess.run(["adb", *a], capture_output=True, **k)
def key(*names, gap=0.5):
    for n in names: sh("shell", "input", "keyevent", "KEYCODE_" + n); time.sleep(gap)
def hold(): sh("shell", "input", "keyevent", "--longpress", "KEYCODE_DPAD_CENTER"); time.sleep(1)
def shot(n):
    open(f"shots/{n}.png", "wb").write(sh("exec-out", "screencap", "-p").stdout); mark("shot " + n)
def mark(t): print(time.strftime("%H:%M:%S"), "==", t, flush=True)
def focused():
    sh("shell", "uiautomator", "dump", "/sdcard/d.xml"); x = sh("exec-out", "cat", "/sdcard/d.xml").stdout.decode(errors="ignore")
    import xml.etree.ElementTree as E
    try: r = E.fromstring(x)
    except Exception: return ""
    return " | ".join(t.get("text") for n in r.iter("node") if n.get("focused") == "true" for t in n.iter("node") if t.get("text"))
def go(text, k="DPAD_DOWN", tries=25):
    for _ in range(tries):
        f = focused()
        if text in f: return True
        key(k, gap=0.3)
    mark(f"COULD NOT REACH {text}; on: {focused()}"); return False
def begin(users, multiview=False, **extra):
    mark(f"START {users} multiview={multiview}")
    sh("shell", "am", "force-stop", PKG); sh("logcat", "-c")
    subs = json.dumps([{"id": u, "name": {"one": "My TV", "two": "Family TV", "spare": "Spare TV"}[u], "server": "http://10.0.2.2:8000", "username": u, "password": "x", "userAgent": "", "streamFormat": "ts"} for u in users])
    p = f'<string name="subscriptions">{html.escape(subs)}</string><string name="activeSubscription">{users[0]}</string><string name="startScreen">live</string>'
    b = {"multiview": multiview, "preview": False, "autoUpdate": False, "animations": False, **extra}
    p += "".join(f'<boolean name="{k}" value="{str(v).lower()}" />' for k, v in b.items())
    x = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>{p}</map>"
    open("/tmp/p.xml", "w").write(x); sh("push", "/tmp/p.xml", "/data/local/tmp/p.xml"); sh("shell", "chmod", "644", "/data/local/tmp/p.xml")
    r = sh("shell", f"run-as {PKG} sh -c 'mkdir -p shared_prefs; cat /data/local/tmp/p.xml > shared_prefs/matchday.xml; ls shared_prefs'"); print(r.stdout, r.stderr)
    sh("shell", "am", "start", "-n", f"{PKG}/com.matchday.tv.MainActivity"); time.sleep(14)
def crash():
    l = sh("logcat", "-d").stdout.decode(errors="ignore")
    open("shots/logcat.txt", "a").write(l)
    i = l.find("FATAL EXCEPTION"); print("CRASH:\n" + l[i:i + 2500] if i >= 0 else "no crash", flush=True)
def openmenu():
    key("DPAD_RIGHT"); go("Harbour News", "DPAD_UP", 6) ; hold(); time.sleep(1)

begin(["two"], True); openmenu(); shot("05-channel-menu"); go("Multiview"); key("DPAD_CENTER", gap=5); shot("06-pick-second")
key("DPAD_DOWN", gap=1); key("DPAD_CENTER", gap=12); shot("10-side-by-side")
key("DPAD_RIGHT", gap=1); shot("11-sound-right"); key("DPAD_CENTER", gap=1.5); shot("12-options"); go("in the corner"); key("DPAD_CENTER", gap=2); shot("13-corner"); time.sleep(8); shot("14-corner-quiet")
key("BACK", gap=5); hold(); shot("20-player-menu"); go("Multiview", tries=3); key("DPAD_CENTER", gap=6); shot("25-from-player"); crash()
begin(["one"], True); openmenu(); go("Multiview"); key("DPAD_CENTER", gap=5); key("DPAD_DOWN", gap=1); key("DPAD_CENTER", gap=2); key("DPAD_RIGHT", "DPAD_CENTER"); time.sleep(20); shot("09-tried-anyway"); crash()
mark("DONE")
