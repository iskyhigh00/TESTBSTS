import json, re, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
ROWS = {}   # clave -> dict(valor, ts, por, actualizado)
STATE = {"tabla": True, "tick": 0}
LOCK = threading.Lock()
def ahora():
    with LOCK:
        STATE["tick"] += 1
        return "2026-10-22T17:00:%02d.%06d+00:00" % ((STATE["tick"] // 1000000) % 60, STATE["tick"] % 1000000)
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def _send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def _auth(self):
        return self.headers.get("Authorization") == "Bearer T1" and self.headers.get("apikey") == "KEY"
    def do_POST(self):
        u = urlparse(self.path); n = int(self.headers.get("Content-Length", 0)); body = self.rfile.read(n).decode()
        if u.path == "/auth/v1/token":
            d = json.loads(body)
            if d.get("email") in ("billmon@test", "admin@robrist.app") and d.get("password") == "ok": return self._send(200, {"access_token": "T1", "expires_in": 3600})
            return self._send(400, {"error_description": "Invalid login credentials"})
        if u.path == "/rest/v1/billmon_kv":
            if not self._auth(): return self._send(401, {"message": "JWT"})
            if not STATE["tabla"]: return self._send(404, {"code": "PGRST205", "message": "no table"})
            pref = self.headers.get("Prefer", ""); filas = json.loads(body); t = ahora()
            for f in filas:
                if f["clave"] in ROWS and "ignore-duplicates" in pref: continue
                if f["clave"] in ROWS and f["ts"] < ROWS[f["clave"]]["ts"]: continue   # trigger billmon_touch: una hora más vieja no pisa
                ROWS[f["clave"]] = {"clave": f["clave"], "valor": f["valor"], "ts": f["ts"], "por": f.get("por"), "actualizado": t}
            return self._send(201, {})
        self._send(404, {})
    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if u.path == "/__borrar":   # solo para la prueba: la Bitácora borra una fila
            ROWS.pop(q.get("clave", [""])[0], None); return self._send(200, {})
        if u.path != "/rest/v1/billmon_kv": return self._send(404, {})
        if not self._auth(): return self._send(401, {"message": "JWT"})
        if not STATE["tabla"]: return self._send(404, {"code": "PGRST205", "message": "no table"})
        rows = sorted(ROWS.values(), key=lambda r: (r["actualizado"], r["clave"]))
        a = q.get("actualizado")
        if a:
            v = a[0]
            if v.startswith("gte."): rows = [r for r in rows if r["actualizado"] >= v[4:]]
            else: rows = [r for r in rows if r["actualizado"] > v.replace("gt.", "", 1)]
        o = q.get("or")   # keyset: (actualizado.gt."T",and(actualizado.eq."T",clave.gt."K"))
        if o:
            m = re.match(r'\(actualizado\.gt\."(.*?)",and\(actualizado\.eq\."(.*?)",clave\.gt\."(.*)"\)\)$', o[0])
            t, _, k = m.group(1), m.group(2), m.group(3)
            rows = [r for r in rows if r["actualizado"] > t or (r["actualizado"] == t and r["clave"] > k)]
        for c0 in q.get("clave", []):   # varios filtros sobre la misma columna se suman (Y), como PostgREST
            if c0.startswith("like."):
                pref = c0[5:].rstrip("*"); rows = [r for r in rows if r["clave"].startswith(pref)]
            elif c0.startswith("not.like."):
                pref = c0[9:].rstrip("*"); rows = [r for r in rows if not r["clave"].startswith(pref)]
            elif c0.startswith("in.("):
                claves = c0[4:-1].split(","); rows = [r for r in rows if r["clave"] in claves]
            elif c0.startswith("eq."):
                rows = [r for r in rows if r["clave"] == c0[3:]]
        for t0 in q.get("ts", []):
            if t0.startswith("gt."): rows = [r for r in rows if r["ts"] > int(t0[3:])]
        if q.get("order", [""])[0].startswith("ts.desc"):
            rows = sorted(rows, key=lambda r: -r["ts"])
        sel = q.get("select", [""])[0]
        if "->>" in sel:   # select=alias:valor->>campo (texto), como PostgREST
            sal = []
            for r in rows:
                o = {}
                for parte in sel.split(","):
                    if "->>" in parte:
                        alias, resto = parte.split(":", 1); campo = resto.split("->>")[1]; v = r["valor"].get(campo)
                        o[alias] = None if v is None else str(v)
                    else: o[parte] = r.get(parte)
                sal.append(o)
            rows = sal
        lim = int(q.get("limit", ["1000"])[0]); off = int(q.get("offset", ["0"])[0])
        self._send(200, rows[off:off + lim])
    def do_DELETE(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if u.path != "/rest/v1/billmon_kv": return self._send(404, {})
        if not self._auth(): return self._send(401, {"message": "JWT"})
        pref = q.get("clave", ["like."])[0][5:].rstrip("*"); est = q.get("valor->>estado", [""])[0].replace("eq.", "", 1)
        for k in [k for k, r in ROWS.items() if k.startswith(pref) and (not est or r["valor"].get("estado") == est)]: ROWS.pop(k)
        self._send(204, {})
    def do_PUT(self):
        n = int(self.headers.get("Content-Length", 0)); d = json.loads(self.rfile.read(n).decode()); STATE.update(d); self._send(200, STATE)
ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
