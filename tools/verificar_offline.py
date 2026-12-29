#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Verificación OFFLINE del proyecto PelisLatino Android.

No necesita JDK, Android SDK, Gradle ni red: se ejecuta con la librería estándar
de Python (y `node --check`, si Node está instalado). Comprueba la integridad del
código tal como se entrega, no una reimplementación:

  · estructura y archivos obligatorios
  · los 272 JSON del catálogo: sintaxis, referencias del índice y recuentos
  · los 135 XML de res/ + AndroidManifest.xml: bien formados
  · sintaxis JS/MJS (node --check) y Python (compile)
  · consistencia de recursos R.* usados en Java frente a los definidos
  · equilibrio de llaves/páréntesis y nombre de clase por fichero .java
  · contratos del manifiesto, FileProvider y reglas de copia de seguridad
  · versión/Gradle (nombre del proyecto, media3, targetSdk, versionName)
  · invariantes funcionales v7.39.15 (sin salto a hermanas, fusión sin pérdida)
  · higiene del repo (local.properties fuera, .gitignore)

Uso:  python3 tools/verificar_offline.py           # texto, exit 0 si todo verde
      python3 tools/verificar_offline.py --json   # detalle legible por máquina

Los avisos (p. ej. el TLS permisivo deliberado) NO hacen fallar la batería:
se reportan aparte porque cambiarlos exige probar en un dispositivo real.
"""

from __future__ import annotations

import argparse
import collections
import glob
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = 'app/src/main/res'
JAVA = 'app/src/main/java'
CAT = 'app/src/main/assets/catalogo'

RESULTADOS: list[dict] = []
AVISOS: list[str] = []


def registrar(nombre: str, ok: bool, detalle: str, estado: str | None = None) -> None:
    RESULTADOS.append({
        'nombre': nombre,
        'estado': estado or ('ok' if ok else 'fallo'),
        'detalle': detalle,
    })


def ruta(rel: str) -> str:
    return os.path.join(RAIZ, rel)


def leer(rel: str) -> str:
    with open(ruta(rel), encoding='utf-8', errors='replace') as fh:
        return fh.read()


# ─────────────────────────────── estructura ────────────────────────────────
def check_estructura() -> None:
    obligatorios = [
        'README.md', 'settings.gradle', 'build.gradle', 'app/build.gradle',
        'gradle/libs.versions.toml', 'gradle/wrapper/gradle-wrapper.jar',
        'app/src/main/AndroidManifest.xml',
        'app/src/main/assets/drama_auto.js',
        'app/src/main/assets/catalogo/indice.json',
        'app/src/test/java', 'tests_python', 'tools', 'docs',
        '.gitignore',
    ]
    faltan = [p for p in obligatorios if not os.path.exists(ruta(p))]
    registrar('estructura', not faltan,
              '%d/%d rutas obligatorias presentes' % (len(obligatorios) - len(faltan), len(obligatorios))
              + ('; faltan: ' + ', '.join(faltan) if faltan else ''))


# ─────────────────────────────── catálogo JSON ─────────────────────────────
def check_catalogo() -> None:
    ficheros = sorted(glob.glob(ruta(CAT + '/**/*.json'), recursive=True))
    malos = []
    for p in ficheros:
        try:
            with open(p, encoding='utf-8') as fh:
                json.load(fh)
        except Exception as e:
            malos.append((os.path.relpath(p, RAIZ), str(e)[:90]))
    idx = json.loads(leer(CAT + '/indice.json'))
    cats = idx.get('categories', [])
    rotas, conteos, vacias = [], [], []
    referenciados = set()
    for c in cats:
        f = c.get('file')
        referenciados.add(f)
        p = ruta(CAT + '/' + f) if f else None
        if not f or not p or not os.path.isfile(p):
            rotas.append((c.get('name'), f))
            continue
        with open(p, encoding='utf-8') as fh:
            d = json.load(fh)
        n = len(d.get('channels', []))
        if c.get('count') is not None and c['count'] != n:
            conteos.append((c.get('name'), c['count'], n))
        if n == 0:
            vacias.append(c.get('name'))
    todos = {os.path.relpath(p, ruta(CAT)) for p in ficheros}
    huerfanos = todos - referenciados - {'indice.json'}
    total = sum(len(json.load(open(ruta(CAT + '/' + c['file']), encoding='utf-8')).get('channels', []))
                for c in cats if c.get('file') and os.path.isfile(ruta(CAT + '/' + c['file'])))
    ok = not (malos or rotas or conteos or huerfanos)
    registrar('catalogo_json', ok,
              '%d JSON válidos, %d categorías, %d canales de semilla, '
              '%d refs rotas, %d recuentos distintos, %d huérfanos, %d categorías vacías'
              % (len(ficheros), len(cats), total, len(rotas), len(conteos), len(huerfanos), len(vacias)))


# ─────────────────────────────── XML ───────────────────────────────────────
def check_xml() -> None:
    ficheros = sorted(glob.glob(ruta('app/src/main/**/*.xml'), recursive=True))
    malos = []
    for p in ficheros:
        try:
            ET.parse(p)
        except Exception as e:
            malos.append((os.path.relpath(p, RAIZ), str(e)[:90]))
    registrar('xml_bien_formado', not malos,
              '%d/%d XML bien formados' % (len(ficheros) - len(malos), len(ficheros))
              + ('; ' + str(malos[:5]) if malos else ''))


# ─────────────────────────── sintaxis JS / Python ──────────────────────────
def check_js() -> None:
    ficheros = sorted(set(glob.glob(ruta('**/*.js'), recursive=True)
                          + glob.glob(ruta('**/*.mjs'), recursive=True)))
    ficheros = [p for p in ficheros if '/.cache/' not in p and '/google_drive/' not in p
                and '/node_modules/' not in p and '/build/' not in p]
    node = os.environ.get('NODE') or 'node'
    try:
        subprocess.run([node, '--version'], capture_output=True, timeout=10)
    except (OSError, subprocess.TimeoutExpired):
        registrar('js_sintaxis', True, 'Node no disponible: comprobación omitida', 'omitido')
        return
    malos = []
    for p in ficheros:
        r = subprocess.run([node, '--check', p], capture_output=True, text=True, timeout=30)
        if r.returncode != 0:
            malos.append((os.path.relpath(p, RAIZ), (r.stderr or '')[:120].replace('\n', ' ')))
    registrar('js_sintaxis', not malos,
              '%d/%d scripts JS/MJS con node --check' % (len(ficheros) - len(malos), len(ficheros))
              + ('; ' + str(malos[:5]) if malos else ''))


def check_python() -> None:
    ficheros = sorted(glob.glob(ruta('**/*.py'), recursive=True))
    ficheros = [p for p in ficheros if '/.cache/' not in p and '/google_drive/' not in p
                and '/__pycache__/' not in p]
    malos = []
    for p in ficheros:
        try:
            with open(p, encoding='utf-8') as fh:
                compile(fh.read(), p, 'exec')
        except SyntaxError as e:
            malos.append((os.path.relpath(p, RAIZ), str(e)[:100]))
    registrar('python_sintaxis', not malos,
              '%d/%d ficheros Python compilan' % (len(ficheros) - len(malos), len(ficheros))
              + ('; ' + str(malos[:5]) if malos else ''))


# ─────────────────────────── recursos R.* ──────────────────────────────────
def recursos_definidos() -> dict[str, set[str]]:
    res: dict[str, set[str]] = collections.defaultdict(set)
    for p in glob.glob(ruta(RES + '/**/*.xml'), recursive=True):
        s = open(p, encoding='utf-8', errors='replace').read()
        for m in re.finditer(r'@\+id/([A-Za-z0-9_]+)', s):
            res['id'].add(m.group(1))
        if '/values/' in p.replace('\\', '/'):
            for tipo in ('string', 'color', 'dimen', 'style', 'integer', 'bool'):
                for m in re.finditer(r'<%s\s+name="([^"]+)"' % tipo, s):
                    nombre = m.group(1)
                    res[tipo].add(nombre)
                    if tipo == 'style':
                        res[tipo].add(nombre.replace('.', '_'))
    for p in glob.glob(ruta(RES + '/**/*'), recursive=True):
        if not os.path.isfile(p):
            continue
        rel = os.path.relpath(p, ruta(RES)).replace('\\', '/')
        partes = rel.split('/')
        if len(partes) < 2:
            continue
        tipo = partes[0].split('-')[0]
        if tipo in ('values',):
            continue
        nombre = os.path.splitext(partes[-1])[0]
        if nombre.endswith('.9'):
            nombre = nombre[:-2]
        res[tipo].add(nombre)
    return res


def check_recursos() -> None:
    res = recursos_definidos()
    refs: list[tuple[str, str, str]] = []
    for p in glob.glob(ruta(JAVA + '/**/*.java'), recursive=True):
        s = open(p, encoding='utf-8', errors='replace').read()
        for m in re.finditer(r'(?<![.\w])R\.(\w+)\.(\w+)', s):
            refs.append((m.group(1), m.group(2), os.path.relpath(p, RAIZ)))
    faltan = []
    for tipo, nombre, archivo in refs:
        if nombre in res.get(tipo, ()):
            continue
        if tipo == 'style' and nombre.replace('_', '.') in res.get('style', ()):
            continue
        faltan.append((tipo, nombre, os.path.basename(archivo)))
    registrar('recursos_R', not faltan,
              '%d referencias R.* comprobadas contra %d recursos definidos; %d sin resolver'
              % (len(refs), sum(len(v) for v in res.values()), len(set(faltan)))
              + ('; ' + str(sorted(set(faltan))[:8]) if faltan else ''))


# ─────────────────────── análisis léxico mínimo de Java ─────────────────────
def equilibrado(s: str) -> tuple[bool, str]:
    pila = []
    i, n = 0, len(s)
    pares = {')': '(', ']': '[', '}': '{'}
    while i < n:
        c = s[i]
        if c == '/' and i + 1 < n and s[i + 1] == '/':
            j = s.find('\n', i)
            i = n if j < 0 else j + 1
            continue
        if c == '/' and i + 1 < n and s[i + 1] == '*':
            j = s.find('*/', i + 2)
            i = n if j < 0 else j + 2
            continue
        if c in ('"', "'"):
            comilla = c
            i += 1
            while i < n:
                if s[i] == '\\':
                    i += 2
                    continue
                if s[i] == comilla:
                    i += 1
                    break
                i += 1
            continue
        if c in '([{':
            pila.append(c)
        elif c in ')]}':
            if not pila or pila[-1] != pares[c]:
                return False, 'cierre %s inesperado en el carácter %d' % (c, i)
            pila.pop()
        i += 1
    return (not pila, 'pila abierta: %s' % ''.join(pila[-5:]) if pila else 'equilibrado')


def check_java() -> None:
    ficheros = sorted(glob.glob(ruta(JAVA + '/**/*.java'), recursive=True))
    desequilibrados, nombres = [], []
    for p in ficheros:
        s = open(p, encoding='utf-8', errors='replace').read()
        ok, det = equilibrado(s)
        if not ok:
            desequilibrados.append((os.path.basename(p), det))
        base = os.path.splitext(os.path.basename(p))[0]
        if not re.search(r'\b(?:class|interface|enum)\s+' + re.escape(base) + r'\b', s):
            nombres.append(os.path.basename(p))
    registrar('java_equilibrio', not desequilibrados,
              '%d/%d ficheros Java con llaves/páréntesis equilibrados'
              % (len(ficheros) - len(desequilibrados), len(ficheros))
              + ('; ' + str(desequilibrados[:5]) if desequilibrados else ''))
    registrar('java_clases', not nombres,
              '%d/%d clases coinciden con el nombre del fichero'
              % (len(ficheros) - len(nombres), len(ficheros))
              + ('; ' + str(nombres[:5]) if nombres else ''))


# ───────────────────── manifiesto / copias / FileProvider ───────────────────
PREF_SENSIBLES = ('fuente_canales.xml', 'drama_seed.xml', 'api_drama.xml',
                  'drama_local_cache_v1.xml', 'servidores_canal_v2.xml')


def check_manifest() -> None:
    m = leer('app/src/main/AndroidManifest.xml')
    ns = '{http://schemas.android.com/apk/res/android}'
    root = ET.fromstring(m)
    app = root.find('application')
    sin_exported = []
    if app is not None:
        for tag in ('activity', 'receiver', 'provider', 'service'):
            for e in app.findall(tag):
                nombre = e.get(ns + 'name', '?')
                if e.get(ns + 'exported') is None:
                    sin_exported.append('%s:%s' % (tag, nombre))
    registrar('manifest_exported', not sin_exported,
              'componentes sin android:exported: %d' % len(sin_exported)
              + ('; ' + str(sin_exported[:5]) if sin_exported else ''))


def check_copias() -> None:
    problemas = []
    for rel in ('app/src/main/res/xml/backup_rules.xml',
                'app/src/main/res/xml/data_extraction_rules.xml'):
        s = leer(rel)
        for pref in PREF_SENSIBLES:
            if pref not in s:
                problemas.append('%s no excluye %s' % (os.path.basename(rel), pref))
    m = leer('app/src/main/AndroidManifest.xml')
    if 'android:allowBackup="false"' not in m and 'fullBackupContent' not in m:
        problemas.append('allowBackup sin reglas')
    registrar('copias_sin_secretos', not problemas,
              '%d preferencias sensibles excluidas en ambas reglas; %d problemas'
              % (len(PREF_SENSIBLES), len(problemas))
              + ('; ' + str(problemas[:5]) if problemas else ''))


def check_file_provider() -> None:
    s = leer('app/src/main/res/xml/provider_paths.xml')
    root = ET.fromstring(s)
    tipos = [e.tag for e in root]
    nombres = [e.get('name') for e in root]
    raices = [e.tag for e in root if e.get('path') == '.' and e.tag in
              ('external-path', 'external-files-path', 'external-cache-path', 'external-media-path')]
    duplicados = [n for n, c in collections.Counter(nombres).items() if c > 1]
    ok = not raices and not duplicados and 'cache-path' in tipos and 'public-downloads' in tipos
    registrar('file_provider', ok,
              'tipos=%s; raíces externas expuestas=%d; nombres duplicados=%d'
              % (','.join(tipos), len(raices), len(duplicados)))


# ───────────────────────────── Gradle / versión ────────────────────────────
def check_gradle() -> None:
    s = leer('settings.gradle')
    g = leer('app/build.gradle')
    toml = leer('gradle/libs.versions.toml')
    problemas = []
    if 'rootProject.name = "PelisLatino"' not in s:
        problemas.append('settings.gradle no nombra el proyecto PelisLatino')
    vm = re.search(r'versionName\s+"([^"]+)"', g)
    vc = re.search(r'versionCode\s+(\d+)', g)
    ts = re.search(r'targetSdk\s+(\d+)', g)
    if not vm or not vc:
        problemas.append('falta versionName/versionCode')
    if not ts or int(ts.group(1)) < 34:
        problemas.append('targetSdk < 34')
    media = re.findall(r'^media3[\w-]*\s*=\s*\{[^}]*version\.ref\s*=\s*"([^"]+)"', toml, re.M)
    if not media or len(set(media)) != 1:
        problemas.append('las dependencias media3 no comparten una sola versión: %s' % media)
    registrar('gradle_version', not problemas,
              'versionName=%s, versionCode=%s, targetSdk=%s, media3=%s; %d problemas'
              % (vm.group(1) if vm else '?', vc.group(1) if vc else '?',
                 ts.group(1) if ts else '?', ','.join(sorted(set(media))) or '?', len(problemas))
              + ('; ' + str(problemas[:4]) if problemas else ''))


# ───────────────────── invariantes funcionales v7.39.15 ────────────────────
def check_invariantes() -> None:
    player = leer(JAVA + '/dza/fut/paipo/PlayerActivity.java')
    fusion = leer(JAVA + '/dza/fut/paipo/FusionRejilla.java')
    stream = leer(JAVA + '/dza/fut/paipo/StreamResolver.java')
    pelis = leer(JAVA + '/dza/fut/paipo/PelisStreamResolver.java')
    detalle = leer(JAVA + '/dza/fut/paipo/PelisDetailActivity.java')
    pelis_serv = leer(JAVA + '/dza/fut/paipo/PelisServidores.java')
    m3u8 = leer(JAVA + '/dza/fut/paipo/M3u8PelisResolver.java')
    manifiesto = leer('app/src/main/AndroidManifest.xml')
    comprobaciones = [
        ('sin salto a hermanas', 'PERMITIR_HERMANAS = false' in player),
        ('la rejilla fusiona sin perder la semilla', 'sinPerderNinguno' in fusion
         and 'HashSet' in fusion),
        ('la cura headless se lanza desde DramaFondo',
         'DramaFondo.abrirCaptadorHeadless(this)' in player),
        ('el captador visible no se repone', 'abrirCaptadorVisiblePara(' not in player),
        # Arreglo del resolver de películas (2026-11-23): el filtro de falsos
        # tiene que ser por segmento delimitado, no "contiene ad/ima/geo".
        ('filtro de falsos delimitado en StreamResolver',
         '(?:^|[/._])(check|ping|validate|geo|ad|ads|ima' in stream),
        ('deepExtract desescapa \\/ y desempaqueta',
         'replace("\\\\/", "/")' in pelis and 'JsUnpacker.unpack(packed)' in pelis),
        ('limite de la ficha coherente (35 s, sin reintento tras timeout)',
         'resolverConLimite(url, 35_000)' in detalle
         and 'TimeoutException te' in detalle and '25_000' not in detalle),
        # 4 servidores y rescate en Brave (2026-12-29): los embeds del sitio
        # se piden una sola vez al fallar la cadena, se fusionan sin duplicar
        # y el diálogo los ofrece para la app o para Brave/navegador.
        ('embeds del sitio enumerados (sin inventar URLs)',
         'extraerEmbedsDelJson' in m3u8 and 'resolverServidores(String id' in m3u8),
        ('fusion de los 4 servidores sin duplicar',
         'void fusionar(Servidores destino' in pelis_serv),
        ('la ficha consulta al sitio y ofrece Brave',
         'M3u8PelisResolver.resolverServidores(idBuscado, seBuscado, epBuscado)' in detalle
         and 'PelisServidores.fusionar(fusionados, fusionables)' in detalle
         and 'NavegadorExterno.abrir(this, url)' in detalle),
        ('Brave visible en Android 11+ (<queries>)',
         'com.brave.browser' in manifiesto and 'com.brave.browser_beta' in manifiesto
         and '<queries>' in manifiesto),
    ]
    mal = [n for n, ok in comprobaciones if not ok]
    registrar('invariantes_v73915', not mal,
              '%d/%d invariantes presentes' % (len(comprobaciones) - len(mal), len(comprobaciones))
              + ('; fallan: ' + ', '.join(mal) if mal else ''))


# ───────────────────────────── higiene repo ────────────────────────────────
def check_higiene() -> None:
    problemas = []
    if os.path.exists(ruta('local.properties')):
        problemas.append('local.properties versionado (ruta del SDK de otra máquina)')
    gi = leer('.gitignore')
    for necesario in ('local.properties', 'app/build/', '*.apk', 'google_drive/'):
        if necesario not in gi:
            problemas.append('.gitignore no ignora %s' % necesario)
    registrar('higiene_repo', not problemas,
              '%d problemas de higiene' % len(problemas)
              + ('; ' + str(problemas) if problemas else ''))


# ───────────────────────────── avisos ──────────────────────────────────────
def avisos() -> None:
    player = leer(JAVA + '/dza/fut/paipo/PlayerActivity.java')
    if 'setDefaultHostnameVerifier((h, s) -> true)' in player:
        AVISOS.append('TLS permisivo global (trust-all + hostname verifier) en '
                      'PlayerActivity.configurarSSLInseguroUniversal(): decisión '
                      'deliberada para streams de terceros; documentada en README.')
    m = leer('app/src/main/AndroidManifest.xml')
    if 'android:usesCleartextTraffic="true"' in m:
        AVISOS.append('usesCleartextTraffic=true: necesario para las listas IPTV '
                      'HTTP del catálogo; no se puede cerrar sin partir el catálogo.')


def main() -> int:
    ap = argparse.ArgumentParser(description='Verificación offline de PelisLatino')
    ap.add_argument('--json', action='store_true', help='salida JSON')
    args = ap.parse_args()

    for fn in (check_estructura, check_catalogo, check_xml, check_js, check_python,
               check_recursos, check_java, check_manifest, check_copias,
               check_file_provider, check_gradle, check_invariantes, check_higiene):
        try:
            fn()
        except Exception as e:  # una comprobación rota no debe silenciar al resto
            registrar(fn.__name__, False, 'EXCEPCIÓN: %s: %s' % (type(e).__name__, e))
    avisos()

    fallos = [r for r in RESULTADOS if r['estado'] == 'fallo']
    omitidos = [r for r in RESULTADOS if r['estado'] == 'omitido']

    if args.json:
        print(json.dumps({
            'raiz': RAIZ,
            'resultados': RESULTADOS,
            'avisos': AVISOS,
            'resumen': {'ok': len(RESULTADOS) - len(fallos) - len(omitidos),
                        'fallos': len(fallos), 'omitidos': len(omitidos)},
        }, ensure_ascii=False, indent=2))
    else:
        print('Verificación offline — PelisLatino (%s)' % RAIZ)
        print('=' * 78)
        for r in RESULTADOS:
            marca = {'ok': 'OK  ', 'fallo': 'FALLO', 'omitido': 'OMIT.'}[r['estado']]
            print('[%s] %-22s %s' % (marca, r['nombre'], r['detalle']))
        print('=' * 78)
        print('%d comprobaciones · %d OK · %d fallos · %d omitidas'
              % (len(RESULTADOS), len(RESULTADOS) - len(fallos) - len(omitidos),
                 len(fallos), len(omitidos)))
        for a in AVISOS:
            print('AVISO: ' + a)
    return 1 if fallos else 0


if __name__ == '__main__':
    sys.exit(main())
