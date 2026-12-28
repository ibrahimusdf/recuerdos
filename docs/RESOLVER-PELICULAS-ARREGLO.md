# Arreglo del resolver de películas — 2026-11-23

Cadena que resuelve una película al pulsar **Reproducir**:
`PelisServidores` (embed69 + vidsrc) → `PelisDetailActivity.resolverServidorUrl`
→ `Embed69Resolver` / `VimeusResolver` / `PelisStreamResolver`
(vsembed WASM+token, OkHttp profundo, WebView) → `PlayerActivity.resolverInteligente`
con `StreamResolver` como genérico.

## Fallos reproducidos antes de tocar nada

Medidos con una réplica en Python de los regex/límites tal cual estaban en la
fuente (`/tmp/repro_resolver.py` en el sandbox):

| # | Fallo | Evidencia |
|---|---|---|
| 1 | `StreamResolver.FAKE_M3U8` era un "contiene": `.*(ad\|ima\|geo\|…).*` Sin delimitadores, **3 de 3** URLs legítimas de prueba se marcaban falsas: `…/hls/adaptive/index.m3u8`, `…/master.m3u8?token=9f3ade71bc…`, `…/master.m3u8?t=deadbeef99` | El stream se rechazaba en la intercepción WebView y en el atajo directo para siempre |
| 2 | `PelisStreamResolver.deepExtract` buscaba `.m3u8` en el HTML crudo: la config escapada `https:\/\/cdn\/master.m3u8` daba **0 matches**; y si el player venía empaquetado (vidhide/vimeos) solo se logueaba "packer detectado" | OkHttp rendido; solo quedaba esperar 28 s al WebView |
| 3 | El puente WASM (`decryptViaWebView`) solo aceptaba URLs con `master.m3u8`: un payload `["…/index.m3u8?token=abc"]` devolvía `[]` → "WASM decrypt vacío" | Todo el camino vsembed vidsrc moría habiendo espejos válidos |
| 4 | `PelisDetailActivity` cortaba cada servidor a **25 000 ms** con 2 reintentos, pero el máximo interno de `PelisStreamResolver` es WebView 28 000 ms / `invokeAny` 31 000 ms | La estrategia WebView **nunca** podía ganar en el 1er intento; el 2º duplicaba la espera lanzando otra resolución en paralelo |
| 5 | `getBaseUrl`/`origen` construían `protocol://host` sin puerto | Referer/Origin rotos para streams en puerto no estándar (`http://127.0.0.1:4000/…` salía sin `:4000`); `resolveUrl` rompía además las relativas de protocolo `//host/cosa` |
| 6 | `extractRealUrl`: con `?r=<base64>&src=home` el charset fallaba por el `&` externo y se devolvía el envoltorio sin resolver | Cadena de envoltorios anidados muerta |

Además, por inspección: el jar de cookies de `Embed69Resolver` era un
`HashMap` sin sincronizar llamado desde varios hilos; `descifrar` exigía
base64 estándar con padding y texto limpio desde el byte 0; el pre-warm de
`PlayerActivity` solo usaba `StreamResolver` (embed69/vimeus/vsembed nunca se
precalentaban); el WebView del decrypt WASM no figuraba en
`destruirWebViewsActivos()`; `tryFastExtraction` lanzaba
`IllegalArgumentException` (no `IOException`) con iframes relativos y no
filtraba falsos; `JsUnpacker` no traducía `\uXXXX`/`\n` del payload empaquetado.

## Arreglos

| Archivo | Cambio |
|---|---|
| `StreamResolver.java` | `FAKE_M3U8` delimitado por segmento (el mismo criterio que PelisStreamResolver); `isRealStream`/`primerM3u8Real`/`limpiarHtml`/`origenConPuerto`/`extractRealUrl` package-private probables; `getBaseUrl` y `completarUrl` conservan puerto y resuelven relativas puras; `tryFastExtraction` desescapa `\/` y `&amp;`, salta falsos, completa relativos y captura `Exception` |
| `PelisStreamResolver.java` | `deepExtract` normaliza `\/`+`&amp;` y **desempaqueta** con `JsUnpacker` antes de rendirse; `extraerUrlsDecrypt` acepta cualquier `.m3u8/.mpd` real (no solo `master`); `extractRealUrl` prueba el prefijo base64 antes del `&`, base64url OK; `getBaseUrl`/`resolveUrl` con puerto y protocolo-relativas vía `URL(URL,rel)`; el WebView profundo hace `onReceivedSslError.proceed()` (como StreamResolver) y devuelve las cookies del CDN; `foundStream` rechaza falsos por content-type; el WebView del WASM entra en la lista global de limpieza; `getToken` entiende `{"token":"…"}` además del JWT a pelo |
| `Embed69Resolver.java` | `CookieJarEnMemoria` sincronizado; `descifrar` tolera base64url/sin padding/blancos y recorta basura inicial hasta `http` (el propio test replicaba la lógica: ahora se prueba el método real); `origen` con puerto; `limpiarCierreUrl` recorta `)`, backtick, `,` y `;` que el regex se llevaba del JS desempaquetado; regex de Anubis flexible en atributos; guarda si la URL no trae `/` tras el host |
| `PelisDetailActivity.java` | Límite por servidor **35 000 ms** (> 31 000 interno) y **sin reintento tras `TimeoutException`** (reintentar tras 35 s solo duplica espera y lanza resolución paralela) |
| `PlayerActivity.java` | `resolverSegunUrl(Context, String, Consumer)` estático compartido: el reproductor delega con su log en pantalla y el pre-warm (`resolverYGuardar`) usa el mismo despacho (vimeus/embed69/vsembed ya se precalientan) |
| `VimeusResolver.java` | Regex del bloque `data` y de `file:` sin exigir orden de atributos ni comillas dobles |
| `M3u8PelisResolver.java` | `esValido()` acepta master con `?token=…` y mayúsculas (antes `endsWith(".m3u8")`), y el embed de respaldo |
| `JsUnpacker.java` | Traduce `\uXXXX`, `\n`, `\r`, `\t` al parsear el payload (antes quedaban literales: `https:\u002F\u002F…` salía roto) |
| `tools/verificar_offline.py` | 3 invariantes nuevos en `check_invariantes` (7/7) que fijan el filtro delimitado, el desempaquetado/desescapado y el límite de 35 s |
| `app/src/test/java/dza/fut/paipo/ResolverPeliculasTest.java` | **Nueva batería JVM** (16 tests): falsos delimitados, primer m3u8 real tras desescapar, puerto en origen, `?r=` con `&`, base64url, puente WASM con `index.m3u8`, `descifrar` real contra el fixture de Shawshank + casos sintéticos, `limpiarCierreUrl`, `esValido` tokenizado, escapes del unpacker y contratos de fuente anti-regresión |

## Verificación medida

Este sandbox sigue sin JDK/Android SDK (sin red hacia Maven/Gradle), así que
**la suite JUnit no se ha ejecutado aquí** — se ejecuta con
`./gradlew :app:testDebugUnitTest` en un equipo con JDK 17 + SDK 36. Lo que sí
se midió:

| Comprobación | Resultado |
|---|---|
| Réplica Python con los patrones **extraídos de la fuente ya arreglada** | StreamResolver y PelisStreamResolver: los 5 casos (3 legítimos con "ad" + 2 falsos) correctos |
| Parser Java (`java-parser`, npm) sobre los 8 ficheros tocados + el test nuevo | 9/9 OK; y 70/70 en todo `app/src/main/java` |
| `python3 tools/verificar_offline.py` | **14 OK · 0 fallos**, invariantes 7/7 |
| Prueba negativa del verificador | Reinyectando el `FAKE_M3U8` viejo → exit 1 y señala `filtro de falsos delimitado`; restaurado → exit 0 |
| `python3 -m unittest discover -s tests_python -v` | **Ran 11 · OK (skipped=2)** (las 2 omitidas son las de siempre: JVM y ZIP del autor) |

## Pendiente (no sustituible aquí)

- Ejecutar `./gradlew :app:testDebugUnitTest` (los 714 casos + los 16 nuevos)
  en máquina con JDK/Android SDK.
- Probar en el móvil: una película de embed69 (LAT), una de vidsrc/vsembed y
  una cuyo master se sirva como `index.m3u8`, mirando el log
  `M3u8PelisResolver`/`[PELIS-DBG]`.
