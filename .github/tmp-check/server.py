import json,sys,http.server
# usage: server.py films series poster.jpg ; the same catalogue for every login, like two logins with one provider
NF,NS,IMG=int(sys.argv[1]),int(sys.argv[2]),open(sys.argv[3],'rb').read()
B='http://10.0.2.2:8123/img/'
def cats(n): return [{"category_id":str(i),"category_name":f"Group {i}"} for i in range(1,n+1)]
def j(x): return json.dumps(x).encode()
FILMS=j([{"num":i,"name":f"The Example Film Number {i} ({1950+i%75})","stream_id":i,"stream_icon":f"{B}t/p/w600_and_h900_bestv2/aBcDeFgHiJkLmNoPqRsTuVwX{i}.jpg","rating":str(i%10)+".5","category_id":str(1+i%60),"container_extension":"mkv","added":str(1700000000+i)} for i in range(1,NF+1)])
SHOWS=j([{"num":i,"name":f"The Example Show Number {i}","series_id":i,"cover":f"{B}t/p/w600_and_h900_bestv2/sBcDeFgHiJkLmNoPqRsTuVwX{i}.jpg","plot":"Some words about this show. "*10,"genre":"Drama","releaseDate":"2020-01-01","rating":"7.5","category_id":str(1+i%60),"last_modified":str(1700000000+i)} for i in range(1,NS+1)])
NC=int(sys.argv[4])
LIVE=j([{"num":i,"name":f"UK Example Channel {i} HD","stream_id":1000+i,"stream_icon":f"{B}logo{i}.jpg","epg_channel_id":f"ch{i}.uk","category_id":"1","tv_archive":0} for i in range(1,NC+1)])
import time
f=lambda t: time.strftime('%Y%m%d%H%M%S +0000',time.gmtime(t)); T0=int(time.time())//3600*3600-3600
G=NC//4 if NC>100 else 0
XML=('<?xml version="1.0"?><tv>'+''.join(f'<channel id="ch{i}.uk"><display-name>UK Example Channel {i}</display-name></channel>' for i in range(1,G+1))+''.join(f'<programme start="{f(T0+k*3600)}" stop="{f(T0+k*3600+3600)}" channel="ch{i}.uk"><title>Example Programme {i} {k}</title><desc>{"Some words about this programme. "*4}</desc></programme>' for i in range(1,G+1) for k in range(24))+'</tv>').encode()
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.0'
    def log_message(s,*a): pass
    def send(s,b,c='application/json'):
        s.send_response(200); s.send_header('Content-Type',c); s.send_header('Content-Length',str(len(b))); s.end_headers()
        try: s.wfile.write(b)
        except OSError: pass
    def do_GET(s):
        p=s.path
        if '/img/' in p: return s.send(IMG,'image/jpeg')
        if 'player_api' in p:
            if 'get_vod_streams' in p: return s.send(FILMS)
            if 'action=get_series&' in p or p.endswith('action=get_series'): return s.send(SHOWS)
            if '_categories' in p: return s.send(j(cats(60) if 'live' not in p else cats(1)))
            if 'get_live_streams' in p: return s.send(LIVE)
            if 'action=' in p: return s.send(b'[]')
            return s.send(j({"user_info":{"auth":1,"status":"Active","max_connections":"2"},"server_info":{}}))
        s.send(XML,'text/xml')
http.server.ThreadingHTTPServer(('0.0.0.0',8123),H).serve_forever()
