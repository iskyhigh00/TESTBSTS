"""Genera las tablas que usa la prueba (antes.txt, despues.txt, ident.txt, ack.txt, flash.txt) desde las capturas.
Uso: python3 -I make_tables.py <carpeta_con_pcapng>   (cada captura se busca por el nombre que se indica abajo)"""
import sys, glob, os, collections
D = sys.argv[1]
PARSE = os.path.join(os.path.dirname(__file__), "..", "parse_advance.py")

def load(pattern, dev=None):
    f = glob.glob(os.path.join(D, "*" + pattern + "*"))[0]
    ns = {}; sys.argv = ["x", f] + ([str(dev)] if dev else [])
    src = open(PARSE).read().split("ok = sum")[0]
    exec(src, ns); return ns["rows"]

def table(rows, lo=None, hi=None):
    out = []
    for k, (i, d, pl) in enumerate(rows):
        if not d.startswith("OUT") or (lo and not lo <= i <= hi): continue
        cmd, payload = pl[2] & 0x7F, pl[4:-2]
        if cmd == 1: continue
        want = (payload[2] | payload[3] << 8) + 10 if cmd == 6 and len(pl) == 14 else None
        for j, d2, p2 in rows[k + 1:k + 8]:
            if d2.startswith("IN") and ((want is None and len(p2) > 10) or want == len(p2) or cmd in (0x17, 0x20, 0x2E, 0x1E)):
                out.append((cmd, payload.hex(), p2.hex())); break
    return out

def dump(name, t):
    open(name, "w").write("".join(f"{c:02X} {p or '-'} {r}\n" for c, p, r in t))

reset = load("resetear_contabilidad")
dump("antes.txt", table(reset, 290, 345)); dump("despues.txt", table(reset, 640, 690))
dump("ident.txt", table(load("lectura_y_calibracion"), 38, 360))
dump("ack.txt", [(0x17, "", "0a00178002001000005e"), (0x2E, "16261610", "0a002e0002001000f636"), (0x20, "", "0a00200002001000540f")])
# carga de bill-set: pares OUT/IN del equipo en modo descarga (el de mas trafico con cmd 0B)
rows = load("carga_de_billset", 22)
pairs = []
for k, (i, d, pl) in enumerate(rows):
    if d.startswith("OUT"):
        nxt = next((r for r in rows[k + 1:k + 4] if r[1].startswith("IN")), None)
        pairs.append((pl.hex(), nxt[2].hex() if nxt else "-"))
        if (pl[2] & 0x7F) == 2: break
open("flash.txt", "w").write("".join(f"{a} {b}\n" for a, b in pairs))
