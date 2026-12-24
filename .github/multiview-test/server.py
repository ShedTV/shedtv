"""Pretend TV provider: enforces max connections by cutting off the oldest one."""
import base64, json, subprocess, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
LIMITS = {"one": 1, "two": 2, "spare": 1}
NAMES = ["Harbour News HD", "Garden Channel HD", "Garden Channel UHD", "Match Day One HD", "Retro Films HD"]
SHOWS = ["Morning Headlines", "Allotment Rescue", "Allotment Rescue", "Rovers v United", "The Night Train"]
live, lock = {}, threading.Lock()
def log(*a): print(time.strftime("%H:%M:%S"), *a, flush=True)
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def js(self, o):
        b = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        u = urlparse(self.path); q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path == "/player_api.php":
            a = q.get("action"); user = q["username"]
            if a is None: return self.js({"user_info": {"auth": 1, "status": "Active", "max_connections": str(LIMITS[user]), "exp_date": None}, "server_info": {}})
            if a == "get_live_categories": return self.js([{"category_id": "1", "category_name": "UK | Entertainment"}])
            if a == "get_live_streams": return self.js([{"stream_id": i + 1, "num": i + 1, "name": n, "category_id": "1", "epg_channel_id": None, "tv_archive": 0} for i, n in enumerate(NAMES)])
            if a == "get_short_epg":
                i = int(q["stream_id"]) - 1; t = int(time.time()) // 3600 * 3600
                return self.js({"epg_listings": [{"title": base64.b64encode(SHOWS[i].encode()).decode(), "description": "", "start_timestamp": str(t), "stop_timestamp": str(t + 7200)}]})
            return self.js([])
        if u.path.startswith("/live/"):
            _, _, user, _, f = u.path.split("/"); n = int(f.split(".")[0])
            me = object()
            p = subprocess.Popen(["ffmpeg", "-v", "error", "-re", "-stream_loop", "-1", "-i", f"/tmp/ch/{n}.ts", "-c", "copy", "-f", "mpegts", "-"], stdout=subprocess.PIPE)
            with lock:
                c = live.setdefault(user, {}); c[me] = p
                log("OPEN ", user, NAMES[n - 1], "open now:", len(c))
                while len(c) > LIMITS[user]:
                    k = next(iter(c)); c.pop(k).kill(); log("KICKED oldest on", user)
            self.send_response(200); self.end_headers()
            try:
                while (d := p.stdout.read(18800)): self.wfile.write(d)
            except OSError: pass
            p.kill()
            with lock: live[user].pop(me, None); log("CLOSE", user, NAMES[n - 1], "open now:", len(live[user]))
            self.close_connection = True; return
        self.send_error(404)
ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()
