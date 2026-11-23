# PelisLatino 7.39.14 — Argelia 1 sí emite: medido contra la API real

`versionCode 105` · `versionName 7.39.14` · sobre la 7.39.13 (code 104)

## El usuario tenía razón, y por qué el logcat no lo mostraba

Medido hoy, contra la API y el proxy de verdad (no simulado a mano):

```
GET /opciones/232425/live_tv_aljeria1
  n=0  marcador  https://dat3.datahostingapiservices.online/mirsp/uapyxvjlhwts/index.html   200 · emite=TRUE
  n=1  otra      youtube @zizouphotographie                                                  404 · emite=false
  n=2  otra      youtube @dzkora.algerie                                                     200 · emite=false
  n=3  otra      youtube @Lyes18                                                             200 · emite=false
  n=4  directa   http://149.62.177.98:8000/play/a00i/index.m3u8                          (sin dato) · false
  n=5  directa   https://cdn02.hta.dz/abr_htatv/PROGRAMME_NATIONAL/playlist.m3u8          (sin dato) · false
```

Y la opción **0** es un manifiesto HLS vivo (se pidió y devolvió `#EXTM3U` con segmentos
`k9x_…js` de 10 s, avanzando entre peticiones). La proxada `/p/232425/live_tv_aljeria1/0.m3u8`
responde **200 en ~0,3–0,4 s**.

**Por qué el logcat no lo veía:** el log es de la **v7.39.10**, que *no* consultaba la API
en arranque (`sin respuesta útil … en 12464 ms — plan B local`) y la carrera solo tenía
**2** opciones: las dos directas muertas. La opción buena (`n=0`) estaba *dentro* del
`backup` de glasbi, pero nadie la pidió al proxy porque no había respuesta de la API.

## La prueba de la carrera, con el código de la app

Compilado `CarreraDeOpciones.java` y `DramaResolucion.java` **sin tocar** y ejecutado contra
las 6 opciones reales (con la misma regla de `ApiDrama.aOpciones`: cada opción se pide por
`/p/{codigo}/{id}/{n}.m3u8`):

```
[875 ms] descartada (http 502) -> /p/…/3.m3u8
[1219 ms] descartada (SocketException) -> /p/…/1.m3u8
[1219 ms] descartada (SocketException) -> /p/…/4.m3u8
[1219 ms] descartada (SocketException) -> /p/…/2.m3u8
[1219 ms] descartada (SocketException) -> /p/…/5.m3u8
[1217 ms] GANADORA manifiesto #EXTM3U -> /p/232425/live_tv_aljeria1/0.m3u8

RESULTADO: ganadora «manifiesto #EXTM3U» http=200 en 1212 ms
```

Gana la opción correcta, y las perdedoras se cortan (esos `SocketException` son el
`disconnect()` de `cortarTodas` interrumpiendo lecturas en curso, no fallos de red).

## El fallo que sí queda, medido hoy

El **primer** GET del día al proxy tardó **12,36 s**: es Render dormido. `ApiDrama.TIEMPO_MS`
son **12 000 ms** → ese primer intento se iba a perder. La v7.39.3 ya tenía la cura
(`TIEMPO_DESPERTAR_MS = 45 s`), pero **atada al enfriamiento**: si el canal anterior hizo
saltar el enfriamiento, `pedirOpciones` devolvía `null` **sin preguntar**. Para Argelia 1 eso
es fatal: sin la API no hay `/p/…/0.m3u8`, y sin ella el canal no tiene nada que emitir.

**v7.39.14:** la consulta que decide el canal se hace **siempre**, y durante el
enfriamiento se hace con tope de despertar (45 s). El enfriamiento sigue valiendo para lo
demás. Medido después: la API contestó en **0,08 s** con Render despierto.

## Pruebas

**703 pruebas, 11 fallos heredados.** Dos pruebas se ajustaron a propósito, porque
afirmaban justo lo que este pedido derriba (`cuandoLaApiCaeNoSeVuelveAPreguntar` y
`elTopeDaTiempoALaApiMasLenta` comprobaban que `pedirOpciones` devolviera `null` sin red;
ahora comprueban que la puerta se abre). Nuevo caso:
`unCanalNuevoPreguntaALaApiAunqueVengaDeUnEnfriamiento`.
APK 24,6 MB, `aapt2`: `105` / `7.39.14`.

## Honestidad sobre los límites de esta prueba

Lo que está probado: que Argelia 1 **emite**, que la opción 0 es la buena, y que la carrera
del código real la elige en ~1,2 s. Lo que **no** puedo probar desde aquí: el vídeo
pintándose en el móvil con este APK. Eso necesita el logcat de la 7.39.14 — y esta vez
tiene que aparecer `Drama v7.39.14 (code 105)`.
