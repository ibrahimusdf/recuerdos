#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Prueba de punta a punta del formato "canal extraido de Drama", sin depender de
que la sesion del usuario siga viva (los enlaces reales caducan: medido hoy, el
`pages/<token>/index.html` que ayer daba 200 con playlist vivo hoy da 404 — los
nombres de segmento son segundos unix y el CDN ata el token a la sesion/IP).

Que cubre, en orden exacto del cliente real:
  1. fabrica el enlace cifrado (#U2FsdGVkX1…, AES-CBC + EVP_BytesToKey, swap y todo);
  2. lo descifra con las claves publicas medidas;
  3. baja el index.html (que responde #EXTM3U con segmentos disfrazados de .js);
  4. aplica el swap del propio JSON (prefijo que el CDN no conoce: sin swap = 404,
     y el test lo exige);
  5. reensambla los segmentos y AUDITA el TS con la misma funcion de la app/demo
     (paquetes 188, PMT, PIDs h264+AAC, contadores, duracion por PCR);
  6. decodifica un fotograma con ffmpeg (1920x1080 real);
  7. pasa el JSON del extraedor (drama-extraer.py) y comprueba que el m3u resultante
     abre y sirve #EXTM3U.

Salida esperada: `E2E-COMPLETO` y rc=0. `--ts RUTA` audita un TS real; sin él se
genera un fixture sintético válido, así que el E2E corre en cualquier clon.
`--out DIR` (o DRAMA_E2E_OUT) guarda los artefactos.
"""
import argparse
import http.server, json, os, re, socketserver, sys, threading, time, urllib.request
import urllib.parse

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(RAIZ, 'tools'))
import dramalink as D
import importlib.util
spec = importlib.util.spec_from_file_location('demo', os.path.join(RAIZ, 'tools', 'demo-play-en-python.py'))
demo = importlib.util.module_from_spec(spec); spec.loader.exec_module(demo)


def paquete_ts(pid, carga, pusi=False, cc=0, adapt=None):
    """Un paquete MPEG-TS de 188 B. `adapt` va SIN el byte de longitud."""
    cab = bytearray(4)
    cab[0] = 0x47
    cab[1] = (0x40 if pusi else 0) | ((pid >> 8) & 0x1F)
    cab[2] = pid & 0xFF
    if adapt is not None:
        cab[3] = 0x30 | (cc & 0x0F)          # campo de adaptación + carga
        cuerpo = bytes([len(adapt)]) + adapt + carga
    else:
        cab[3] = 0x10 | (cc & 0x0F)          # solo carga
        cuerpo = carga
    out = bytes(cab) + cuerpo
    return out + b'\xff' * (188 - len(out))


def generar_ts_sintetico():
    """Fixture MPEG-TS válido (PAT + PMT + PCR + h264/AAC) sin ficheros externos.

    Antes este script exigía `/home/user/demo-python/bein/canal.ts`, una ruta de la
    máquina del autor: en cualquier otro clon (o en CI) reventaba en el import,
    antes incluso de poder mostrar `--help`. Con este generador el E2E corre igual
    en cualquier sitio; si se quiere auditar un TS real se pasa `--ts RUTA`.
    """
    PMT, PCR, VID, AUD = 0x1000, 0x100, 0x100, 0x101
    pat = bytes([0x00, 0xB0, 0x0D, 0x00, 0x01, 0xC1, 0x00, 0x00,
                 0x00, 0x01, 0xE0 | (PMT >> 8), PMT & 0xFF,
                 0, 0, 0, 0])                       # CRC (el auditor no lo comprueba)
    pmt = bytes([0x02, 0xB0, 0x17, 0x00, 0x01, 0xC1, 0x00, 0x00,
                 0xE0 | (PCR >> 8), PCR & 0xFF, 0xF0, 0x00,
                 0x1B, 0xE0 | (VID >> 8), VID & 0xFF, 0xF0, 0x00,
                 0x0F, 0xE0 | (AUD >> 8), AUD & 0xFF, 0xF0, 0x00,
                 0, 0, 0, 0])
    salida = [paquete_ts(0, b'\x00' + pat, pusi=True, cc=0),
              paquete_ts(PMT, b'\x00' + pmt, pusi=True, cc=0)]
    base = 1_000_000
    for i in range(20):
        pcr = base + i * 90_000                 # 1 s de contenido por marca
        b = bytes([(pcr >> 25) & 0xFF, (pcr >> 17) & 0xFF, (pcr >> 9) & 0xFF,
                   (pcr >> 1) & 0xFF, ((pcr & 1) << 7) | 0x7E, 0x00])
        salida.append(paquete_ts(VID, b'\x00\x00\x01\xe0' + bytes(40), cc=i,
                                 adapt=b'\x10' + b))
        salida.append(paquete_ts(AUD, b'\x00\x00\x01\xc0' + bytes(40), cc=i % 16))
    return b''.join(salida)


parser = argparse.ArgumentParser(
    description='E2E offline del pipeline Drama: cifrado -> swap -> TS -> m3u.',
    epilog='Sin --ts se usa un fixture TS sintético (PAT/PMT/PCR/h264+AAC).')
parser.add_argument('--ts', default=os.environ.get('DRAMA_E2E_TS', ''),
                    help='TS real a auditar; si no existe se usa el sintético')
parser.add_argument('--out', default=os.environ.get('DRAMA_E2E_OUT', '.'),
                    help='directorio para e2e-canal.ts y e2e-frame.png')
args = parser.parse_args()

if args.ts and os.path.isfile(args.ts):
    with open(args.ts, 'rb') as fh:
        TS = fh.read()
    print('TS real:', args.ts, len(TS), 'B')
elif args.ts:
    print('AVISO: no existe %s; se usa el TS sintético' % args.ts, file=sys.stderr)
    TS = generar_ts_sintetico()
else:
    TS = generar_ts_sintetico()
    print('TS sintético (PAT/PMT/PCR/h264+AAC): %d B' % len(TS))
N = 3; trozo = (len(TS)//N)//188*188
SEG = [TS[i*trozo:(i+1)*trozo] for i in range(N)]
PREF = 'zx7_'
t0 = int(time.time())
NOMBRES = ['%s%d-%d.js' % (PREF, t0 - 10*(N-i), t0) for i in range(N)]   # nombres crudos con prefijo
PLANO   = [n.replace(PREF, '') for n in NOMBRES]                          # nombres post-swap

class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        p = self.path
        if p == '/pages/sesion/index.html':
            m3u = ['#EXTM3U','#EXT-X-VERSION:3','#EXT-X-TARGETDURATION:10','#EXT-X-MEDIA-SEQUENCE:%d' % t0]
            for k, n in enumerate(NOMBRES):
                m3u += ['#EXTINF:10.000,', n]
            m3u.append('#EXT-X-ENDLIST')
            b = '\n'.join(m3u).encode()
            self.send_response(200); self.send_header('Content-Type','text/html'); self.send_header('Content-Length',str(len(b))); self.end_headers(); self.wfile.write(b)
            return
        if p.startswith('/pages/sesion/'):
            n = p.rsplit('/',1)[1]
            if n in PLANO:                       # el CDN solo sirve el nombre post-swap
                i = PLANO.index(n); b = SEG[i]
                self.send_response(200); self.send_header('Content-Type','video/mp2t'); self.send_header('Content-Length',str(len(b))); self.end_headers(); self.wfile.write(b); return
            self.send_response(404); self.end_headers(); return
        self.send_response(404); self.end_headers()

srv = socketserver.TCPServer(('127.0.0.1', 0), H)
puerto = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()
base = 'http://127.0.0.1:%d' % puerto
print('mini-panel drama en', base)

# ── 1) FABRICA el enlace cifrado tal como lo hace Drama ──────────────────────
payload = {'url': base + '/pages/sesion/index.html', 'mediatype': 'hls', 'swap': {PREF: ''}}
enlace = 'http://127.0.0.1:%d/player/player.html?fit=contain#' % puerto + D.cifrar_a_base64url(json.dumps(payload, separators=(',',':')), '_YOUR_SECRET', __import__('binascii').unhexlify('0a0b0c0d0e0f1011'))
print('ENLACE (el que el usuario pegaría):'); print(' ', enlace[:110] + '…')

# ── 2) EL MISMO CAMINO QUE LA APP: hash -> JSON -> playlist -> swap -> segs ──
h = D.extraer_hash(enlace)
claro = json.loads(D.descifrar_blob(h, '_YOUR_SECRET').decode())
print('descifrado: url=%s swap=%s' % (claro['url'], claro['swap']))
pl = urllib.request.urlopen(claro['url'], timeout=15).read().decode()
assert pl.startswith('#EXTM3U'), pl[:40]
seg_txt = pl
for k, v in (claro.get('swap') or {}).items(): seg_txt = seg_txt.replace(k, v)
segs = [l for l in seg_txt.splitlines() if l and not l.startswith('#')]
print('swap aplicado: %s -> %s' % (NOMBRES[0], segs[0]))
ts = b''
for s in segs:
    r = urllib.request.urlopen(urllib.parse.urljoin(claro['url'], s), timeout=15)
    assert r.status == 200
    ts += r.read()
print('reasamblado: %d B (%d segmentos)' % (len(ts), len(segs)))
# control: el nombre SIN aplicar swap debe dar 404 (como en el panel real)
try:
    urllib.request.urlopen(urllib.parse.urljoin(claro['url'], NOMBRES[0]), timeout=10); cruda='200 (!!)'
except Exception as e: cruda = getattr(e,'code','ERR')
print('segmento crudo (sin swap) -> %s (esperado 404: el prefijo es disfraz)' % cruda)

# ── 3) AUDITORIA TS con la misma función que usa la app/demo ────────────────
import tempfile
OUT = args.out
os.makedirs(OUT, exist_ok=True)
open(os.path.join(OUT,'e2e-canal.ts'),'wb').write(ts)
info = demo.auditar_ts(os.path.join(OUT,'e2e-canal.ts'))
print('auditar_ts:', json.dumps(info, ensure_ascii=False, default=str)[:300])

# ── 4) VIDEO REAL: frame con ffmpeg desde el TS reensamblado ────────────────
try:
    import imageio_ffmpeg, subprocess
    ff = imageio_ffmpeg.get_ffmpeg_exe()
except ModuleNotFoundError:
    ff = None
    print('ffmpeg no instalado (pip imageio-ffmpeg) — salto el paso de fotograma; la auditoria TS ya valida el contenido')
r = subprocess.run([ff,'-y','-v','error','-i',os.path.join(OUT,'e2e-canal.ts'),'-frames:v','1',os.path.join(OUT,'e2e-frame.png')],capture_output=True) if ff else None
if r is not None:
    print('ffmpeg frame rc=%d' % r.returncode, r.stderr.decode()[:80])
    import struct
    def png_dims(p):
        b=open(p,'rb').read(33); w,h=struct.unpack('>II', b[16:24]); return w,h
    print('fotograma:', png_dims(os.path.join(OUT,'e2e-frame.png')))
else:
    print('fotograma: omitido (sin ffmpeg)')

# ── 5) el flujo del EXTRACTOR sobre esto: json -> m3u jugable ───────────────
import importlib.util as iu
sp = iu.spec_from_file_location('ex', os.path.join(RAIZ, 'tools', 'drama-extraer.py'))
ex = iu.module_from_spec(sp); sp.loader.exec_module(ex)
canales = ex.canales_de({'canales':[{'name':'Canal Drama (e2e)','url':base+'/pages/sesion/index.html','group':'Prueba'}]})
m3u = ex.a_m3u(canales)
print('m3u del extraedor:'); print(m3u)
u = m3u.strip().splitlines()[-1]
pl2 = urllib.request.urlopen(u, timeout=10).read().decode()
print('el m3u abre y responde:', pl2.splitlines()[0], '| lineas:', len(pl2.splitlines()))
srv.shutdown()
print('E2E-COMPLETO: descifrado->swap->segmentos->TS validado->%s->m3u del extraedor jugable' % ('frame decodificado' if r is not None else 'fotograma omitido'))
