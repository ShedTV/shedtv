import json,os,sys,time,http.server
from datetime import datetime,timezone
D=os.path.dirname(os.path.abspath(__file__)); T=(int(time.time())+int(sys.argv[1]))//60*60
open('/tmp/T','w').write(str(T))
MAX={'u':int(sys.argv[2]),'u2':1}; LIVE={'u':[],'u2':[]}; T0=time.time()
def log(m): open('/tmp/streams','a').write(f'{time.time()-T:.0f}s {m}\n')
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
            def pr(i,a,b,t,d='Test'): return f'<programme start="{f(a)}" stop="{f(b)}" channel="s{i}"><title>{t}</title><desc>{d}</desc></programme>'
            for i in range(1,5):
                x+=pr(i,T-7200,T,f'Earlier show {i}')+pr(i,T,T+3600,f'Big Programme {i}','S1 E1 First')
                x+=pr(i,T+3600,T+7200,'News')
                for d in range(1,6): x+=pr(i,T+86400*d,T+86400*d+3600,f'New: Big Programme {i}',f'S1 E{d+1}')
                x+=pr(i,T+86400*5+7200,T+86400*5+10800,f'Big Programme {i}','S1 E6')
            return s.send((x+'</tv>').encode(),'text/xml')
        if 'player_api' in p:
            if 'get_live_categories' in p: r=[{"category_id":"1","category_name":"Shed"}]
            elif 'get_live_streams' in p: r=[{"num":i,"name":f"Shed Channel {i}","stream_id":100+i,"epg_channel_id":f"s{i}","category_id":"1","tv_archive":0} for i in range(1,5)]
            elif 'action=' in p: r=[]
            else: r={"user_info":{"auth":1,"status":"Active","max_connections":str(MAX.get(p.split("username=")[1].split("&")[0],1))},"server_info":{}}
            return s.send(json.dumps(r).encode(),'application/json')
        if '/live/' in p:
            u=p.split('/live/')[1].split('/')[0]; n=p.split('/')[-1].split('.')[0]; c={'n':n,'cut':False,'b':0}
            # Over the limit: the oldest connection is cut off
            while len(LIVE[u])>=MAX[u]: o=LIVE[u].pop(0); o['cut']=True; log(f"CUT {u} {o['n']}")
            LIVE[u].append(c); log(f'OPEN {u} {n}')
            s.send_response(200); s.send_header('Content-Type','video/mp2t'); s.end_headers()
            fn=f'{D}/s.ts'; rate=os.path.getsize(fn)/600*1.05
            try:
                with open(fn,'rb') as h:
                    s.wfile.write(h.read(200000))
                    while not c['cut'] and (b:=h.read(int(rate/4))): s.wfile.write(b); c['b']+=len(b); time.sleep(.25)
            except OSError: pass
            if c in LIVE[u] and not c['cut']: LIVE[u].remove(c)
            log(f"CLOSE {u} {n} after {c['b']//1000} kB")
            return
        if '/state' in p: return s.send(' '.join(f"{u}:{c['n']}:{c['b']}" for u in LIVE for c in LIVE[u]).encode(),'text/plain')
        s.send(b'{}','application/json')
http.server.ThreadingHTTPServer(('0.0.0.0',8123),H).serve_forever()
