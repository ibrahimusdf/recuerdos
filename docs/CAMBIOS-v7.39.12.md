# PelisLatino 7.39.12 — la carrera: un solo ganador, una sola entrega

`versionCode 103` · `versionName 7.39.12` · sobre la 7.39.11 (code 102)

> Los cambios se hacen sobre la carrera que ya existía (`CarreraDeOpciones.java`), no se
> rehace desde cero. **No se añade ni una cabecera HTTP**: el fallo medido era un
> `ConnectException` — la petición no llegaba ni a salir.

## Por qué (lo medido, que no es la 7.39.11)

El logcat que se tiene es el de la **7.39.10 (code 101)**, así que no dice cómo corre la
7.39.11. Lo que sí fija los números es lo observado en Argelia 1:

| dato | valor |
|---|---|
| respuesta del resolver de la API | **~12,5 s** |
| la carrera se cerró | **sin ganadora, a los ~15 s** |
| una opción (fuente directa) | `ConnectException` repetido |
| otra opción | error de DNS (`UnknownHost`) |

Con eso, el tope de lectura (15 s) no era el problema: el tiempo se iba **antes** de
conectar. De ahí los seis puntos.

## 1. Un solo ganador, una sola entrega

La url directa que devolvía `glbr` (la de *glasbi*) iba **dos veces** al reproductor: una
llamando a `resolverStreamDirecto(rr[0], …)` y otra porque además se metía en la carrera.
Dos caminos decidiendo a la vez sobre la misma fuente.

Ahora esa url **es una candidata más**:

```java
DramaResolucion.Opcion deGlasbi = DramaResolucion.directaCon(rr[0], null, streamReferer);
log("🏁 la directa de glasbi entra a la carrera como una candidata más");
lanzarCarrera("glbr resolvió", deGlasbi);
```

La única coordinación que entrega es `aplicarGanadora` → `aplicarGanadoraYa` →
`probarServidor`. Un ganador, una entrega.

## 2. Lo que llega tarde ya no hace cola

`lanzarCarrera` corría en un `newSingleThreadExecutor`. Si la API contestaba mientras la
primera carrera seguía viva (los ~12,5 s de arriba), sus opciones se quedaban detrás en la
fila del hilo y se probaban cuando ya no servían.

- `CarreraDeOpciones.correrConAmpliacion(cands, cola, oyente)`: sondeos **por tandas** y,
  entre tanda y tanda, se recoge lo que haya llegado a la cola. Se suman en marcha, con el
  mismo filtro de candidatas y sin repetir urls.
- En `PlayerActivity`, si ya hay carrera en marcha las nuevas van a `colaParaLaCarrera`.
- Si la carrera anterior murió **sin ganadora**, `probarLoQueLlegoTarde()` la vuelve a
  lanzar con lo tardío: no se tira nada.
- Al cambiar de canal la cola se limpia.

## 3. Timeout de conexión separado del de lectura

```java
TOPE_CONEXION_MS = 6000     // nuevo, fijo: si no conecta en 6 s, ese host no está
TOPE_MS          = 15000    // lectura (sin cambios)
TOPE_PROXY_MS    = 22000    // lectura a través del proxy (sin cambios)
```

Y el fallo se nombra por lo que es: `esFalloDeConexion(Throwable)` reconoce
`ConnectException`, `NoRouteToHostException`, `UnknownHostException` y los
`SocketTimeoutException` cuyo mensaje habla de *connect* (recorriendo las causas). Esos
salen como **`"sin conexion"`**; un *read timed out* sigue siendo `"timeout"` y conserva su
reintento. Un `ConnectException` no se reintenta en el mismo intento.

## 4. Las perdedoras se cancelan de verdad

Poner una bandera no interrumpe un `read()` bloqueado. La carrera ahora lleva una lista de
conexiones vivas (`vivas`), y `cortarTodas()` hace `disconnect()` sobre todas:

- en el instante en que una opción gana (no cuando el bucle principal se entera),
- y otra vez al cerrar la carrera.

## 5. Solo se recuerda lo que el reproductor confirmó

- `recordarServidorQueFunciona` sale sin apuntar nada si no hubo `STATE_READY`
  (`if (!streamReady) return;`). Se retira la excepción de la 7.39.5 que guardaba la
  proxada por el simple hecho de haberla intentado.
- Una sonda que no conecta ahora es **muerte rotunda** (`esMuerteRotunda` incluye
  `"sin conexion"` y `"timeout"`), se apunta como fallo del canal y esa url no se
  reintenta en ese arranque.
- El fallo **caduca a las 6 h** (`ServidoresDelCanal.CADUCA_EL_FALLO_MS`): un host que se
  cayó una tarde no arrastra el canal para siempre. El éxito no caduca.

## 6. Medido por etapas

`RegistroCarga` apunta ahora las cuatro:

| # | línea |
|---|---|
| 1 | `resolver canal (2 POST)` |
| 2 | `ganadora de la carrera` (+ ms y motivo) |
| 3 | `primer HTTP de reproducción` (+ código), solo la primera vez por canal |
| 4 | `primer fotograma (ExoPlayer)` |

## Pruebas

`Carrera73912Test` (nuevo, 18 casos) cubre: topes, `esFalloDeConexion` (incluido que
«read timed out» **no** lo es y que se ve aunque venga envuelto), muerte rotunda por
conexión, `recoger()` de lo tardío (sin repetir, sin embeds, cola vacía), `cortarTodas`
(3 conexiones, lista nula), caducidad del fallo frente al éxito, la directa de `glasbi`
como candidata y **no** entregada por el camino directo, y las cuatro etapas.

**Suite: 700 pruebas, 11 fallos heredados** (los mismos de siempre, todos previos a este
pedido). APK `assembleDebug` de 24,6 MB con `aapt2`: `versionCode='103' versionName='7.39.12'`.
