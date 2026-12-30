import json,sys,http.server
# usage: server.py films series poster.jpg ; the same catalogue for every login, like two logins with one provider
NF,NS,IMG=int(sys.argv[1]),int(sys.argv[2]),open(sys.argv[3],'rb').read()
B='http://10.0.2.2:8123/img/'
def cats(n): return [{"category_id":str(i),"category_name":f"Group {i}"} for i in range(1,n+1)]
def j(x): return json.dumps(x).encode()
FILMS=j([{"num":i,"name":f"The Example Film Number {i} ({1950+i%75})","stream_id":i,"stream_icon":f"{B}t/p/w600_and_h900_bestv2/aBcDeFgHiJkLmNoPqRsTuVwX{i}.jpg","rating":str(i%10)+".5","category_id":str(1+i%60),"container_extension":"mkv","added":str(1700000000+i)} for i in range(1,NF+1)])
SHOWS=j([{"num":i,"name":f"The Example Show Number {i}","series_id":i,"cover":f"{B}t/p/w600_and_h900_bestv2/sBcDeFgHiJkLmNoPqRsTuVwX{i}.jpg","plot":"Some words about this show. "*10,"genre":"Drama","releaseDate":"2020-01-01","rating":"7.5","category_id":str(1+i%60),"last_modified":str(1700000000+i)} for i in range(1,NS+1)])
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
            if 'get_live_streams' in p: return s.send(j([{"num":i,"name":f"Channel {i}","stream_id":100+i,"category_id":"1"} for i in range(1,5)]))
            if 'action=' in p: return s.send(b'[]')
            return s.send(j({"user_info":{"auth":1,"status":"Active","max_connections":"2"},"server_info":{}}))
        s.send(b'<?xml version="1.0"?><tv></tv>','text/xml')
http.server.ThreadingHTTPServer(('0.0.0.0',8123),H).serve_forever()
