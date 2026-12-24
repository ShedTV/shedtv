import json,os,sys,time,http.server
from datetime import datetime,timezone
D=os.path.dirname(os.path.abspath(__file__)); T=int(time.time())+int(sys.argv[1])
open('/tmp/T','w').write(str(T))
def f(t): return datetime.fromtimestamp(t,timezone.utc).strftime('%Y%m%d%H%M%S +0000')
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.0'
    def log_message(s,*a): pass
    def send(s,b,c): s.send_response(200); s.send_header('Content-Type',c); s.end_headers(); s.wfile.write(b)
    def do_GET(s):
        p=s.path
        if 'xmltv.php' in p:
            x='<?xml version="1.0"?><tv>'
            for i in range(1,5): x+=f'<channel id="s{i}"><display-name>Shed {i}</display-name></channel>'
            starts={1:T,2:T+60,3:T+6000,4:T+6000}
            for i,t in starts.items():
                x+=f'<programme start="{f(T-7200)}" stop="{f(t)}" channel="s{i}"><title>Earlier show {i}</title></programme>'
                x+=f'<programme start="{f(t)}" stop="{f(t+3600)}" channel="s{i}"><title>Big Programme {i}</title><desc>Test</desc></programme>'
            return s.send((x+'</tv>').encode(),'text/xml')
        if 'player_api' in p:
            if 'get_live_categories' in p: r=[{"category_id":"1","category_name":"Shed"}]
            elif 'get_live_streams' in p: r=[{"num":i,"name":f"Shed Channel {i}","stream_id":100+i,"epg_channel_id":f"s{i}","category_id":"1","tv_archive":0} for i in range(1,5)]
            elif 'action=' in p: r=[]
            else: r={"user_info":{"auth":1,"status":"Active","max_connections":"2"},"server_info":{}}
            return s.send(json.dumps(r).encode(),'application/json')
        if '/live/' in p:
            n=p.split('/')[-1].split('.')[0]
            open('/tmp/streams','a').write(f'{time.time():.0f} {n}\n')
            s.send_response(200); s.send_header('Content-Type','video/mp2t'); s.end_headers()
            fn=f'{D}/{n}.ts'; rate=os.path.getsize(fn)/400*1.3
            try:
                with open(fn,'rb') as h:
                    s.wfile.write(h.read(400000))
                    while b:=h.read(int(rate/4)): s.wfile.write(b); time.sleep(.25)
            except OSError: pass
            return
        s.send(b'{}','application/json')
http.server.ThreadingHTTPServer(('0.0.0.0',8123),H).serve_forever()
