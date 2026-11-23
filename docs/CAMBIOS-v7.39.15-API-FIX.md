# v7.39.15 — arreglo de canales Bein (API configurada por defecto)

## Diagnóstico (confirmado con logcat real, 2026-11-21)

El móvil imprimía, para `live_tv_beinsport1` y `live_tv_beinsportnews`:

```
api: sin API configurada — plan B local, como la v7.38.7
```

`ApiDrama.baseConfigurada()` solo leía `SharedPreferences("api_drama","base")` y no
tenía valor por defecto, así que `PlayerActivity.pedirOpcionesALaApi()` salía antes de
pedir `/opciones` y nunca se construían las proxadas `/p/{codigo}/{id}/{n}.m3u8`.
El plan B heredado moría en `primetv.cc.cd` (403 Cloudflare) y en los embeds
`ordernap.net` / `quotarevival.net` (403).

Además, el proxy histórico `https://dramalive-api-08th.onrender.com` devuelve
**503 «This service has been suspended by its owner»**. Reactivarlo no era opción.

## Cambios aplicados

### API (fuente `DramaLive-API-completa/dramalive-worker`)

- Desplegado en Cloudflare Workers: `https://dramalive-api-worker.plisplus.workers.dev`.
- `pyproject.toml` nuevo (pywrangler), `requirements.txt` renombrado a
  `requirements.local.txt`, `drcrypto.py` reescrito con
  `pyaes` puro Python (pycryptodome no tiene wheel para Pyodide) y copia local del
  paquete `pyaes/`.
- `drama_client.py`: import de `ThreadPoolExecutor` y resolución secuencial de opciones
  (Python Workers no puede iniciar hilos).

Mediciones contra el worker (2026-11-21):

| endpoint | resultado |
|---|---|
| `/salud` | 200, 1,9 s |
| `/opciones/232425/live_tv_beinsport1` | 200, 9,6 s, 9 opciones / 4 emitiendo |
| `/p/232425/live_tv_beinsport1/0.m3u8` | 200, `#EXTM3U`, segmentos `/ps/…` |
| `/ps/232425/live_tv_beinsport1/0/…js` | 200, 1,6 MB |
| `/opciones/232425/live_tv_beinsportnews` | 200, 7,6 s, 4 opciones / 1 emitiendo |

### App (`app/src/main/java/dza/fut/paipo/ApiDrama.java`)

- `BASE_POR_DEFECTO = "https://dramalive-api-worker.plisplus.workers.dev"`.
- `baseConfigurada()`: sin clave guardada → el default; `""` → API apagada (v7.38.7);
  un host `*.onrender.com` sigue rechazado.
- `reescribir()`: no altera entradas vacías ni añade/quita el salto final de línea.

### Tests

- `ApiDramaTest.rechazaHostsDeRenderYPorDefectoUsaElProxyPropio`.
- `CanalesQueNoAbrenTest.youtubeNoGastaUnTurnoDelPlanB` actualizado al orden
  «proxy primero».

Quedan 9 fallos **preexistentes** en el snapshot v7.39.15 (marcadores `.LS.`,
clasificación de proxies, plan B), corregidos aguas arriba en v7.39.16; no están
relacionados con este arreglo.

## Verificación en dispositivo (2026-11-21)

Tras `adb install -r -d` del `app-debug.apk` y abrir Bein desde el buscador de canales:

```
🌍 Petición HTTP a: https://dramalive-api-worker.plisplus.workers.dev/p/232425/live_tv_beinsportnews/0.m3u8
✅ Conexión exitosa (HTTP 200)
💾 servidor recordado para este canal: …/p/232425/live_tv_beinsportnews/0.m3u8
🌍 Petición HTTP a: https://dramalive-api-worker.plisplus.workers.dev/ps/232425/live_tv_beinsportnews/0/k9x_…js
✅ Conexión exitosa (HTTP 200)  →  Buffering... → Ready
```

Ya no aparece `api: sin API configurada`, ni los 403 de `ordernap.net` / `primetv.cc.cd`.

## Límites del backend y mitigación aplicada

Límites del plan **Workers Free** (docs Cloudflare, 2026-11-21):

| Recurso | Free |
|---|---|
| Peticiones | 100.000/día (incluye los HIT de caché) |
| CPU por petición | 10 ms |
| Memoria | 128 MB por isolate |
| Subpeticiones | 50 por petición |
| Tamaño del Worker | 64 MiB sin comprimir |

Mitigación desplegada:

- `wrangler.jsonc`: `"cache": { "enabled": true }` → **Workers Cache** delante del
  Worker. En HIT Cloudflare devuelve la respuesta sin ejecutar Python ni llamar al
  proveedor (request collapsing incluido).
- `server.py` envía `Cache-Control` por tipo: `/opciones`, `/canal`, `/canales`,
  `/temas`, `/lista`, `/salud` → 60 s (stale 120 s); `/p/…m3u8` → 3 s;
  `/ps/…` → 300 s (stale 60 s); `hls.min.js` → 1 día.
- Medido con `curl -D -`: primera petición `CF-Cache-Status: MISS`, siguientes `HIT`
  con `Age: 1`, `Age: 2`. Los HIT **siguen descontando** de las 100k/día, pero no
  consumen CPU ni subpeticiones.
- Bundle: 38 MiB / 8,7 MiB gzip (por debajo de 64 MiB). Startup notificado 2,7 s.

Dimensionamiento: un directo con segmentos de ~6 s genera unas **14.400
peticiones/día**. Con caché, el manifiesto se renueva cada 3 s y los segmentos se
sirven 5 min desde el edge; aun así, el límite de 100k/día se alcanza con ~6-7
canales emitiendo las 24 h. Para más canales hace falta el plan Workers Paid (sin
límite de peticiones, 5 min de CPU y 10.000 subpeticiones).

## ACTUALIZACIÓN FINAL (2026-11-22) — esto es lo que quedó en el código

Lo de arriba es el **historial del parche interino**. El estado real de la APK que
hoy se compila y se instala es otro: **no depende del worker ni de Render**.

- `ApiDrama.BASE_POR_DEFECTO = null` (el worker sólo se usa si el usuario guarda una
  base a mano). `esHostRender()` y `esProxyPropio()` impiden que vuelvan a colarse.
- `ApiDramaLocal.java` hace dentro de la app el `glasbi → glbr → #EXTM3U` que hacía
  el backend: sobre AES con `DramaSesion.alambre`, `li0.highperformanceconnect.shop`,
  `re0.highperformanceconnect.shop`, sondas en paralelo con el UA/Referer reales,
  orden por `emite`/latencia y caché de 10 min.
- `PlayerActivity.pedirOpcionesALaApi()` intenta primero el resolvedor local; el
  proxy remoto es el último recurso, nunca el camino por defecto.
- `CarreraDeOpciones` usa `op.ua` en la sonda; `ServidoresDelCanal` descarta las URLs
  recordadas del worker.
- Tests: **719 ejecutados, 9 fallos preexistentes de v7.39.16, 1 skipped**, sin
  regresiones nuevas (`ApiDramaLocalTest`, 6 tests nuevos, pasan).
- APK: `app\build\outputs\apk\debug\app-debug.apk`, 24.634.751 bytes,
  SHA256 `5E576E8F1778FE5A8D2EC17B28E75AE42B0CEB1AA1E37CE9102B8B935D570EFE`.
  El hash de la APK instalada coincide exactamente con éste.

### Evidencia real en el móvil (2026-11-22, `adb logcat -s BLABONGO_DEBUG:D`)

```
local: 1 opciones resueltas DENTRO de la app · 4218 ms (sin API externa)
   · LOCAL DIRECTA api·directa [0] → https://waterera.net/e/ul23u70stbhyy
local: 3 opciones resueltas DENTRO de la app · 3367 ms (sin API externa)
   · LOCAL DIRECTA api·directa [0] → https://max9.maxdataandroid.shop/.../index.html
   · LOCAL DIRECTA api·directa [2] → https://github.com/kusnadipepenk/ntn/raw/master/bs1.m3u8
```

En esa misma captura **no aparece** `dramalive-api-worker.plisplus.workers.dev`
ni `dramalive-api-08th.onrender.com` como base por defecto.

### Verificación final 18:54 (APK 5E3374C5…, ya con los tres arreglos)

Tras el fix de beIN, el logcat definitivo muestra el ciclo completo en
`live_tv_beinsportnews` (PID 30973):

```
18:54:28  👪 zapeo a hermanas desactivado para beIN («bein s. news»)
18:54:32  local: 3 opciones resueltas DENTRO de la app · 6695 ms (sin API externa)
          · LOCAL DIRECTA → https://max10.maxwordsandroidios.shop/pages/raabfcadmqgf/index.html
18:54:33  🏁 carrera ganada en 1027 ms (manifiesto #EXTM3U)
18:54:33  ↪ host de la cadena -> ExoPlayer directo · Cabeceras [User-Agent, Referer]
18:54:34  Buffering...  →  ✅ Conexión exitosa (HTTP 200)
18:54:36  ✅ Ready
18:54:39  💾 servidor recordado para este canal: .../pages/raabfcadmqgf/index.html
18:54:35-18:55:32  peticiones de segmentos .js con HTTP 200 sostenido (>1 min)
```

Los tres arreglos quedan demostrados: **no salta a «beIN Movies Stars»**, la
respuesta local llega en 6,7 s (antes 13,6 s y se descartaba) y la HLS que dio
imagen queda recordada para el próximo arranque. Las líneas de zapeo a hermana
de las 18:52 pertenecen al APK anterior (PID 21410), no a esta versión.

### ACTUALIZACIÓN 19:45 — más velocidad y sin «leña blanca» (2026-11-22)

**1) Caché en disco del resolvedor local.** `ApiDramaLocal` ahora guarda las
filas ya resueltas en `SharedPreferences` (`drama_local_cache_v1`, TTL 30 min).
`enCache()` también la consulta, así que la carrera arranca con opciones en el
primer frame tras reabrir la app. El log distingue el origen:
`local: N opciones (memoria|disco|red) DENTRO de la app · X ms`.

**2) Cero destello blanco.** El WebView del plan B se carga `INVISIBLE` con
fondo negro; solo se muestra cuando `shouldInterceptRequest` ve un segmento
`.ts`/`.m3u8` (`revelarEmbedAhora()`) o, como red de seguridad, a los 2,5 s si
no hubo HTTP 403/401/451 ni página de bloqueo. `embedError` cancela el revelado.
Antes, con 900 ms, el 403 de `waterera.net` llegaba *después* del revelado y se
veía la página blanca; con 2,5 s ya no alcanza a pintarse.

**3) Batería de canales (APK `CB4546DB…`, filtro a 900 ms).** Se probaron 10
canales:
- beIN (News, 1, 9, Max 1, Fr 1, 2, 8, En 1): en todos aparece el cortafuegos
  `👪 zapeo a hermanas desactivado para beIN`, es decir, ya no saltan a
  «beIN Movies Stars».
- `Bein S. 9` (19:24, traza completa): `local: 2 opciones (red) · 6175 ms`,
  `embed visible (sin leña blanca)` a los 900 ms y después un 403 de
  `waterera.net/e/...` que sigue sin dar imagen nativa: **es lo que falta**
  en ese canal, no el salto a hermanas. No se registró `✅ Ready`.
- Alkass 1 y 2: siguen zapando a su hermana (`👪 el canal no emite: se prueba
  su hermana`), comportamiento distinto al de beIN y pendiente de revisar.
- El pase de lista se interrumpió porque el móvil se desconectó de ADB durante
  una recompilación; no se pudo repetir la batería con el filtro a 2,5 s.

**Estado final:** lanzador temporal de pruebas eliminado; tests enfocados
(`ApiDramaLocalTest`, `CanalesQueNoAbrenTest`) en verde; APK final
`app\build\outputs\apk\debug\app-debug.apk`, 25.358.671 bytes,
SHA256 `C474A222D382FEB602549832EAE0D04FE4B810E713D343A6A6898B5358D9D9E7`.
Falta reinstalar cuando el dispositivo vuelva a ADB y repetir la batería.

### VERIFICACIÓN FINAL 23-11-2026 (00:26-00:36, APK 1E9E7C03…)

- **Arranque en frío** (`pm clear`, Bein News): `local: 3 opciones (red) · 3298 ms`,
  carrera ganada en 448 ms y `✅ Ready` 9 s después. El 403 de `ordernap.net`
  llegó a los 2,7 s **sin que apareciera ningún `embed visible` antes**:
  la página blanca ya no se pinta.
- **Reapertura tras force-stop**: `arranque con 3 opciones ... sin red` +
  `local: 3 opciones (disco) · 1 ms`, carrera en 926 ms y `✅ Ready`. La caché
  de disco funciona (el log ya distingue `disco` de `memoria`).
- **Batería repetida, 10 canales**: `✅ Ready` en **Bein News, Bein 1, Bein 9
  (primera pasada), Bein Max 1, Bein Fr 1, Bein 2, Bein 8, Bein En 1, Alkass 1
  y Alkass 2**. En la segunda pasada Bein 9 se quedó en el plan B
  (`embed visible (sin leña blanca)`, sin 403 ni blanco): es intermitente, no
  un salto a hermanas.
- El cortafuegos `👪 zapeo a hermanas desactivado para beIN` aparece en todos
  los beIN; ya no sale «beIN Movies Stars».
- Tests enfocados en verde. APK definitiva sin el lanzador de pruebas:
  SHA256 `C474A222D382FEB602549832EAE0D04FE4B810E713D343A6A6898B5358D9D9E7`,
  25.358.671 bytes. Instalada y hash local = hash instalado.

### MEJORA FINAL 23-11 00:55 — Bein 9 arreglado (10/10 canales)

Causa: la carrera leía `#EXTM3U` en `max9.maxdataandroid.shop/malasp2/.../index.html`,
pero como la URL no encajaba con los hosts de la cadena (`/hd/`, `/fk/`,
`/pages/`…) `probarServidor()` la mandaba al WebView y el canal se quedaba en
el embed sin imagen nativa. Ahora **`aplicarGanadoraYa()` respeta `r.gana`**:
si la carrera ya confirmó el manifiesto, va directo a `ExoPlayer` con el
UA/Referer del proveedor, aunque el nombre parezca un `index.html`.

- Bein S. 9: 4 lanzamientos seguidos, `✅ Ready` en 4/4, sin `embed visible`.
- Batería repetida de 10 canales: **10/10 `✅ Ready`**, todos saliendo de
  `local: … (disco) · 0-3 ms`, sin `BLOQUEADO` y sin saltos a hermanas beIN.
- Tests enfocados (incluido `CarreraDeOpcionesTest`) en verde.
- APK definitiva sin lanzador de pruebas: SHA256
  `3A97BB151519CB083E65A8A2A935BEA39DCCCC645EA263FE2F7A9BEA1AA74403`,
  25.358.883 bytes, instalada con hash idéntico.

### FIX 23-11 01:10 — el toque en la tira NO mueve la fila de canales

El usuario: "el click en canal en el player no debe mover la fila de canales;
el click en un canal normal va player pero regresa a la primera en la fila".

Causa: `zapearCanal()` llamaba a `pintarTiraCanales()`, que hacía
`removeAllViews()` (el `HorizontalScrollView` vuelve a `scrollX = 0`),
reconstruía la ventana y llamaba a `centrarTiraEn()`. Pero `extenderTira()`
añade las tarjetas en otro hilo: el `post()` del centrado podía ejecutarse antes
y encontrar `tiraIndices` vacío, así que no scrolleaba y la fila se quedaba en
la **primera tarjeta de la ventana** (muchas veces el canal 0).

Arreglo:
- `zapearCanal()` ya no reconstruye la tira: llama a `seleccionarEnTira(idx)`,
  que solo cambia `setSelected` en las tarjetas ya visibles. **No borra nada y
  no scrollea**: la fila se queda exactamente donde el usuario la dejó.
- Solo si el canal viene de fuera de la ventana (notificación, hermana,
  agenda) se reconstruye y se centra, y ahora `centrarTiraEnCuandoEste()`
  reintenta hasta que la tarjeta exista antes de hacer `smoothScrollTo`.
- Test nuevo `ClickInmediatoTest.elClickEnUnaTarjetaVisibleNoMueveLaFila`
  que fija el contrato (sin `removeAllViews`, sin `smoothScrollTo` en el toque).
- Tests enfocados en verde (`ClickInmediatoTest`, `ZapeoTiraTest`,
  `PlayerServidoresTest`). `PlayerActivityTest.losCuatroRegistros…` sigue con
  su fallo preexistente de la v7.39.16 (huella `FALLO: clip de relleno
  update.mp4` ya no está en el fuente), ajeno a este cambio.
- APK instalada con el fix: SHA256
  `999DFA57B553F4FEB93555F156217E9D238DBAAB0AC9C4B3E9F5A3D3FF3BBF05`,
  hash local = hash instalado, sin lanzador de pruebas.

### FIX2 23-11 01:30 — NINGÚN canal salta a otro canal

El usuario: "¿a veces zapia a otro canal solo cuando el canal que click no funciona?".
Sí: era la "red de seguridad de las hermanas" de la v7.39.15. Se disparaba
**solo al agotar todas las opciones del canal tocado y no tener imagen**:
primero reutilizaba la última HLS buena de ESE MISMO canal, y si no había,
buscaba en el catálogo otra señal con el mismo nombre sin el paréntesis del
país (p. ej. "National Geographic Wild (Bulgaria)" -> "(Rusia)") y la abría con
un Toast "Ese canal no emite ahora: probando ...". En beIN ya estaba cortado;
en los demás no.

Ahora vale **false para todos** (`PERMITIR_HERMANAS = false`, cortafuegos al
entrar en `probarUnaHermanaDelCanal()`). El canal tocado se agota, se avisa y
se queda; nunca cambia de canal. El interruptor queda para reactivar el
experimento si algún día se pide.

- Test nuevo `ClickInmediatoTest.ningunCanalSaltaAOtroCanalCuandoFalla`.
- Tests enfocados en verde (`ClickInmediatoTest`, `ZapeoTiraTest`,
  `CanalesQueNoAbrenTest`, `PlayerServidoresTest`).
- APK instalada: SHA256
  `3195C2C4900F9DC8DCB423F8B29D3F577304415EB068253C4099324527CCA2FF`,
  hash local = hash instalado, sin lanzador de pruebas.
