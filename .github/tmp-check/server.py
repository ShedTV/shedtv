import json,sys,http.server,os
D=sys.argv[1]; B='http://10.0.2.2:8123/'
IM={n:open(f'{D}/{n}','rb').read() for n in os.listdir(D)}
ok=lambda i:f"{B}img/ok.jpg?{i}"
odd=[ # (label, poster url)
 ("double scheme","http://https://image.tmdb.org/t/p/x{i}.jpg"),("no host","http://"),("https only","https://"),("space host","http://my host/x{i}.jpg"),
 ("double dot","http://a..b/x{i}.jpg"),("dots","http://.../x{i}.jpg"),("long label","http://"+"a"*70+".com/x{i}.jpg"),("long host","http://"+"abcdefgh."*40+"com/x{i}.jpg"),
 ("emoji host","http://\U0001F3AC{i}.com/x.jpg"),("underscore","http://my_host_{i}/x.jpg"),("bracket","http://[::1/x{i}.jpg"),("ipv6","http://[::1]:9/x{i}.jpg"),("port 0","http://10.0.2.2:0/x{i}.jpg"),
 ("big port","http://10.0.2.2:99999/x{i}.jpg"),("spaces path",B+"img/ok.jpg?a b {i} %zz"),("percent host","http://%31%30/x{i}.jpg"),("dash host","http://-bad-/x{i}.jpg"),("refused","http://10.0.2.2:9/x{i}.jpg"),
 ("user info","http://u:p@10.0.2.2:8123/img/ok.jpg?{i}"),("null","http://null/x{i}.jpg"),("star","http://*/x{i}.jpg"),("dup scheme2","http:///x{i}.jpg"),("newline",B+"img/ok.jpg\n?{i}")]
odd+=[(f"file {n}",B+f"img/{n}?{{i}}") for n in sorted(IM)]
odd+=[(f"reply {n}",B+f"r/{n}?{{i}}") for n in ("redirloop","redirbad","redirempty","redirfile","hdrutf","hdrnull","badlen","neglen","gzipbad","s204","s407","s401","badstatus","close","cachebad","ctype")]
names=[("lone surrogate","Film \ud83c {i}"),("low surrogate","\udfac film {i}"),("nul","Film\0 {i}"),("5000 chars","Long film name "*330+"{i}"),("no spaces","X"*20000+"{i}"),("arabic","فيلم مثال {i} (2020)"),("mixed","abc فيلم 123 עברית {i}"),
 ("zalgo","F"+"\u0301\u0316"*200+" {i}"),("emoji zwj","\U0001F468\u200d\U0001F469\u200d\U0001F467"*30+" {i}"),("newlines","A\nB\r\nC\n"*20+"{i}"),("rtl marks","\u202e\u2067film\u2069 {i}"),("blank"," "),("line sep","a\u2028b\u2029c {i}"),("devanagari","उदाहरण फ़िल्म {i}"),("bold math","\U0001D400\U0001D401\U0001D402 {i}")]
cats=[]; films=[]; n=0
def add(label,mk,count=40):
    global n
    c=str(len(cats)+1); cats.append({"category_id":c,"category_name":label})
    for i in range(count):
        n+=1; nm,u,r,y=mk(n); films.append({"num":n,"name":nm,"stream_id":n,"stream_icon":u,"rating":r,"category_id":c,"container_extension":"mkv","added":str(1500000000+n),"year":y})
SET=sys.argv[2]
if SET=='odd':
    for l,u in odd: add("P "+l,lambda i,u=u:(f"Film {i}",u.replace("{i}",str(i)),"5",""))
    for l,t in names: add("N "+l,lambda i,t=t:(t.replace("{i}",str(i)),ok(i),"5",""))
    add("R nan",lambda i:(f"Film {i}",ok(i),"NaN","2020")); add("R long",lambda i:(f"Film {i}",ok(i),"9"*400,"99999")); 
    cats.append({"category_id":"900","category_name":"C \ud83c lone"}); cats.append({"category_id":"901","category_name":"C "+"long "*500}); cats.append({"category_id":"902","category_name":""})
else: # ordinary data, uneven category sizes including empty ones
    for k,c in enumerate([3,900,0,1,2500,7,40,0,300,5000,2,60,0,1200,5,30,800,1,0,15]*3): add(f"Group {k}",lambda i:(f"Ordinary Film Number {i} (20{i%25:02d})",ok(i),str(i%10),""),c)
shows=[{"num":f["num"],"name":f["name"],"series_id":f["stream_id"],"cover":f["stream_icon"],"plot":"p","genre":"g","releaseDate":"2020","rating":f["rating"],"category_id":f["category_id"],"last_modified":f["added"]} for f in films]
j=lambda x: json.dumps(x).encode()
F,S,C=j(films),j(shows),j(cats)
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.0'
    def log_message(s,*a): pass
    def raw(s,b):
        try: s.wfile.write(b)
        except OSError: pass
        s.close_connection=True
    def send(s,b,c='application/json'): s.raw(f"HTTP/1.0 200 OK\r\nContent-Type: {c}\r\nContent-Length: {len(b)}\r\n\r\n".encode()+b)
    def do_GET(s):
        p=s.path; ok=IM['ok.jpg']
        if '/img/' in p:
            n=p.split('/img/')[1].split('?')[0]; return s.send(IM.get(n,ok),'image/jpeg')
        if '/r/' in p:
            k=p.split('/r/')[1].split('?')[0]; h=lambda st,x,b=ok: s.raw(f"HTTP/1.0 {st}\r\n{x}\r\n".encode('utf-8')+b)
            return {'redirloop':lambda:h("302 F",f"Location: {p}\r\n",b''),'redirbad':lambda:h("302 F","Location: http://https://a b/\r\n",b''),'redirempty':lambda:h("302 F","Location: \r\n",b''),'redirfile':lambda:h("302 F","Location: file:///x\r\n",b''),
             'hdrutf':lambda:h("200 OK","X-Name: Фильм é\r\nContent-Type: image/jpeg\r\n"),'hdrnull':lambda:h("200 OK","X-A: a\0b\r\n: v\r\n"),'badlen':lambda:h("200 OK","Content-Length: 999999999\r\n"),'neglen':lambda:h("200 OK","Content-Length: -5\r\n"),
             'gzipbad':lambda:h("200 OK","Content-Encoding: gzip\r\n"),'s204':lambda:h("204 No","Content-Length: 5\r\n"),'s407':lambda:h("407 P","",b''),'s401':lambda:h("401 U","WWW-Authenticate: Basic\r\n",b''),'badstatus':lambda:s.raw(b"garbage\r\n\r\n"),'close':lambda:s.raw(b""),
             'cachebad':lambda:h("200 OK","Cache-Control: max-age=99999999999999999999, =\r\nDate: x\r\nExpires: -1\r\nAge: z\r\nETag: \r\n"),'ctype':lambda:h("200 OK","Content-Type: ;;;/\r\n")}[k]()
        if 'player_api' in p:
            if 'get_vod_streams' in p: return s.send(F)
            if 'action=get_series' in p and '_categories' not in p and '_info' not in p: return s.send(S)
            if '_categories' in p: return s.send(C if 'live' not in p else j([{"category_id":"1","category_name":"L"}]))
            if 'get_live_streams' in p: return s.send(j([{"num":i,"name":f"Channel {i}","stream_id":100+i,"category_id":"1"} for i in range(1,5)]))
            if 'get_vod_info' in p: return s.send(j({"info":{"plot":"words "*50,"genre":"g","rating":"5"},"movie_data":{}}))
            if 'action=' in p: return s.send(b'[]')
            return s.send(j({"user_info":{"auth":1,"status":"Active","max_connections":"2"},"server_info":{}}))
        s.send(b'<?xml version="1.0"?><tv></tv>','text/xml')
http.server.ThreadingHTTPServer(('0.0.0.0',8123),H).serve_forever()
