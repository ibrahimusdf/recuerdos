# Análisis, pruebas y mejoras — PelisLatino v7.39.15

Fecha: 2026-11-23. Repo: `ibrahimusdf/recuerdos`, rama
`arena/fec992d7-recuerdos`. Todo medido sobre el código real; los números de
esta bitácora salen de los comandos que se indican.

## 1. Origen y entorno

| Dato | Valor medido |
|---|---|
| ZIP en Drive | `PelisLatino-Android-v7.39.15-SOLO-CODIGO-v7.39.15-SIN-APK.zip` |
| ID de Drive | `1-KaNzONzm9WisGiRfEATTHDXsnUzkf4N` |
| Tamaño / MD5 | 4 751 462 B · `32b695661503bf0546a31de544712a97` |
| Contenido | 942 entradas · 12 496 219 B sin comprimir · rutas con `\` de Windows (normalizadas al importar) |
| Estado del repo antes | 1 commit (`551fa87 Initial commit`), solo `README.md` de 12 bytes: `# recuerdos` |

Herramientas disponibles en el sandbox: `node v22.22.3`, `python3 3.11.2`, `git`.
**No hay** `java`, `javac`, `gradle` ni Android SDK; el acceso de red está
limitado a github/codeload/api.github/npm/pypi, así que no se pueden descargar
la distribución Gradle 8.13 (`services.gradle.org`), el Android SDK 36 ni las
dependencias de `mavenCentral()`/`google()`.

> Consecuencia honesta: **los 714 casos JUnit de `app/src/test` no se han
> ejecutado aquí**. Los docs del propio ZIP reportan 713–719 pruebas con 9–11
> fallos heredados; eso solo se puede reproducir en un equipo con JDK 17 +
> Android SDK 36. Como aproximación se ejecutaron 203 aserciones de inspección
> de fuente de esa suite con un evaluador Python (0 fallos) y, sobre todo, se
> dejó una batería offline nueva y ejecutable (§4).

## 2. Línea base (antes de tocar nada)

```
$ python3 -m unittest discover -s tests_python -v
Ran 11 tests ... FAILED (failures=4, errors=1, skipped=2)
```

| Prueba | Fallo medido |
|---|---|
| T02 `cosecha_repro.mjs` | `TypeError: Cannot set property navigator of #<Object> which has only a getter` (Node ≥ 21) |
| T03 `cura_aislada_del_player` | `ValueError: substring not found: 'EXTRA_HEADLESS, true'` — el intent vive ahora en `DramaFondo.java` |
| T06 `crypto_interop.mjs` | mismo `navigator` de solo lectura |
| T09 `tiempos_fg_ampliados` | literales v3.2.x que ya no existen: captador visible, `'no lo relanzo…'`, `for (... <= 3; ...)` |
| T12 `glbr_seed_repro.mjs` | mismo `navigator` de solo lectura |

Otros hallazgos medidos en la línea base:

- `python3 tools/drama-e2e.py --help` → `FileNotFoundError:
  /home/user/demo-python/bein/canal.ts`: ruta absoluta de la máquina del autor
  leída **en el import**, antes de poder mostrar la ayuda.
- `tools/aes_bloque.py`: `_compact_word` definido **dos veces** seguidas.
- Catálogo: 272 JSON, 271 categorías, **15 299 canales**, 0 referencias rotas,
  0 recuentos incorrectos, 47 categorías vacías (esperadas: marcadores sin
  semilla). Sin defectos.
- 135 XML bien formados, 28 JS/MJS con `node --check` OK, 18 `.py` compilan.
- `AndroidManifest.xml`: `allowBackup="true"` con `backup_rules.xml` y
  `data_extraction_rules.xml` **vacíos** → Android respalda todas las
  `SharedPreferences`, incluidas `fuente_canales.xml` (sesión DramaLive, código
  FG, panel Xtream), `drama_seed.xml`, `api_drama.xml`,
  `drama_local_cache_v1.xml` y `servidores_canal_v2.xml` (URLs de stream ya
  resueltas).
- `res/xml/provider_paths.xml`: 6 elementos, cuatro de ellos con `path="."`
  sobre `external-path` / `external-files-path` / `external-cache-path` /
  `external-media-path` → cualquier app que reciba un URI con
  `FLAG_GRANT_READ_URI_PERMISSION` podía leer la raíz del almacenamiento
  externo. Además dos elementos compartían `name="external_files"`.
- `settings.gradle`: `rootProject.name = "My Application"`; `local.properties`
  con `sdk.dir=C:\Users\dza\AppData\Local\Android\Sdk` dentro del ZIP.
- `README.md`: 12 bytes, sin instrucciones.

## 3. Mejoras aplicadas

### 3.1 Pruebas que ahora pasan (fallos reales, no maquillaje)

1. **`docs/_mock_navegador.mjs` (nuevo)** + los 3 repros
   (`cosecha_repro.mjs`, `crypto_interop.mjs`, `glbr_seed_repro.mjs`): en vez de
   `globalThis.navigator = ...` se usa `Object.defineProperty`, porque en Node
   22 la propiedad es `configurable` pero **no tiene setter**. Los tres scripts
   vuelven a dar `REPRO_OK`, el JSON de interop y `SEED25_OK/TRAFFIC25_OK`.
2. **`tests_python/test_curacion_v3216.py`**: T03 y T09 se actualizan a la
   arquitectura v7.39.15. Ya no exigen el captador visible (retirado en
   v3.2.47: ahora `notificarCuraFracasada` quema el pid y lanza otra ronda
   headless en 25 s), buscan el intent en `DramaFondo.abrirCaptadorHeadless`,
   reconocen `int intentosMax = rapida ? 1 : 3;` y el log real de los 15 s. Se
   cierran los `open()` sueltos (ResourceWarning).
   Resultado: **11 pruebas → 9 OK, 2 omitidas** (T04 espera resultados JVM y
   T08 espera el ZIP del autor; ambas se omiten por diseño), **0 fallos**.

### 3.2 Herramientas

3. **`tools/drama-e2e.py`**: añade `--help`, `--ts RUTA`, `--out DIR`, carga de
   módulos por ruta absoluta al repo y un **fixture MPEG-TS sintético**
   (PAT + PMT + PCR + h264/AAC, 7 896 B, 42 paquetes de 188 B). Antes el E2E no
   arrancaba en ningún clon; ahora corre entero sin red y sin ficheros externos:
   `E2E-COMPLETO` con `auditar_ts -> true`, 19,0 s de PCR y m3u jugable.
4. **`tools/aes_bloque.py`**: eliminada la definición duplicada de
   `_compact_word`.
5. **`tools/verificar_offline.py` (nuevo)**: 14 comprobaciones con solo stdlib
   (estructura, 272 JSON, 135 XML, 29 JS/MJS, 19 Python, 218 referencias
   `R.*`, equilibrio/nombres de 70 clases Java, manifiesto, copias,
   FileProvider, Gradle, invariantes v7.39.15, higiene). Sale 0 si todo verde;
   `--json` para CI. **Prueba negativa**: al inyectar un `<external-path
   path=".">` devuelve 1 y señala `file_provider` (restaurado después).

### 3.3 Seguridad (cambios de bajo riesgo, sin tocar la reproducción)

6. **`res/xml/provider_paths.xml`**: solo `cache-path` (diagnóstico compartido)
   y `public-downloads` (APK de actualización). Desaparecen las 4 raíces
   externas y el `name` duplicado.
7. **`backup_rules.xml` + `data_extraction_rules.xml`**: `<exclude>` explícito
   de las 5 preferencias con sesión/credenciales/streams, tanto en
   `cloud-backup` como en `device-transfer`. Se conservan a propósito
   `canales_ui.xml` (favoritos) y las preferencias de UI.

### 3.4 Higiene del repo

8. `.gitignore` nuevo (`local.properties`, `app/build/`, `*.apk`,
   `google_drive/`, `.cache/`, `__pycache__`, …). `local.properties` **no se
   importó**: cada máquina genera el suyo.
9. `settings.gradle`: `rootProject.name = "PelisLatino"`.
10. `README.md` real (estructura, build, comandos de verificación, riesgos).
11. `.github/workflows/verificar.yml` (nuevo): en cada push corre la batería
    offline, la suite Python, los 3 autotests y el E2E con Python 3.11 + Node 22.
12. Se documenta la discrepancia de versión: `CAMBIOS-v7.39.15-API-FIX.md`
    habla de «v7.39.16» y de fixes del 23-11, pero `app/build.gradle` sigue en
    `versionCode 106` / `versionName 7.39.15`. **No se cambió** para no alterar
    el identificador de la entrega; si se publica como 7.39.16 hay que subir
    también `versionCode` a 107.

## 4. Verificación final (medida, después de las mejoras)

| Comando | Resultado |
|---|---|
| `python3 tools/verificar_offline.py` | 14 comprobaciones · **14 OK · 0 fallos** |
| `python3 -m unittest discover -s tests_python -v` | **Ran 11 · OK (skipped=2)** |
| `node docs/cosecha_repro.mjs` | `REPRO_OK`, `PARAMS_OK`, `SEED_OK`, `ORDEN_OK`, … (8,3 s) |
| `node docs/crypto_interop.mjs` | 3 vectores `wire` emitidos, exit 0 |
| `node docs/glbr_seed_repro.mjs` | `SEED25_OK`, `JUNK25_OK`, `TRAFFIC25_OK`, exit 0 |
| `python3 tools/dramalink.py verificar` | 5 vectores CryptoJS 4.2.0 OK |
| `python3 tools/drama-live.py verificar` | 3/3 comprobaciones, sin red |
| `python3 tools/drama-extraer.py verificar` | 6 filas → 4 canales, OK |
| `python3 tools/drama-e2e.py --help` | exit 0 |
| `python3 tools/drama-e2e.py --out /tmp/e2e` | `E2E-COMPLETO`, `auditar_ts=true`, 19,0 s PCR |

Detalle de la batería offline:

```
272 JSON válidos · 271 categorías · 15 299 canales · 0 refs rotas
135/135 XML · 29/29 JS/MJS · 19/19 Python
218 referencias R.* → 0 sin resolver · 70/70 clases Java equilibradas
0 componentes sin android:exported · 5 prefs excluidas en ambas reglas
FileProvider: cache-path + public-downloads, 0 raíces externas
versionName=7.39.15, versionCode=106, targetSdk=34, media3 unificado
4/4 invariantes v7.39.15 · 0 problemas de higiene
```

## 5. Riesgos que quedan documentados (no cambiados a ciegas)

- **`PlayerActivity.configurarSSLInseguroUniversal()`**: instala un
  `X509TrustManager` que acepta cualquier certificado y
  `setDefaultHostnameVerifier((h, s) -> true)` como defaults globales de
  `HttpsURLConnection`. Es deliberado (streams de terceros con TLS roto), pero
  debilita el resto de HTTPS de la app. Cambiarlo a una excepción por host
  requiere la batería de 10 canales en el móvil del usuario; aquí no hay
  dispositivo y por eso solo se reporta como AVISO en el verificador.
- `android:usesCleartextTraffic="true"`: necesario para las listas IPTV HTTP
  del catálogo.
- **Suite JVM/Gradle (714 casos)**: sin ejecutar en este sandbox por falta de
  JDK/Android SDK/Maven. Los 9–11 fallos heredados que citan los docs siguen
  pendientes de reproducir en equipo local con
  `./gradlew :app:testDebugUnitTest`.
- Prueba en dispositivo real (zapeo, carrera de opciones, PiP): no sustituible
  por comprobaciones estáticas.
