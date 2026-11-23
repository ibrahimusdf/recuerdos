# PelisLatino 7.39.13 — la carrera enterraba una fuente y el reproductor seguía insistiendo

`versionCode 104` · `versionName 7.39.13` · sobre la 7.39.12 (code 103)

## Primero, el dato incómodo: este log NO es de la 7.39.12

El `logcat` entregado dice en su primera línea de cada canal `Drama v7.39.10 (code 101)`.
Es el mismo aparato y el mismo día (2026-11-19, 19:18–19:28) del log anterior: **no
contiene nada de la 7.39.11, ni de la 7.39.12, ni de la 7.39.13**. No puedo presentar
como probado nada de esas versiones con este archivo.

Lo que sí hace es **demostrar el fallo que la 7.39.12 no había cerrado del todo**, y con
cronómetro.

## Lo que pasó en Argelia 1 (v7.39.10, 19:20:33 → 19:23:03)

| hora | qué |
|---|---|
| 19:20:34.939 | `glasbi` da la directa `http://149.62.177.98:8000/…/index.m3u8` |
| 19:20:34.958 | carrera: 2 opciones (esa IP + `cdn02.hta.dz`) |
| 19:20:43.001 | el **reproductor** ya falla al conectar a esa IP (8 s de tope) |
| 19:20:44.021 | la carrera descarta `cdn02.hta.dz` con `UnknownHostException` |
| 19:20:47.416 | la API no contesta: `12464 ms`, plan B local |
| 19:20:49.970 | la carrera descarta la IP por **`SocketTimeoutException`** |
| 19:20:49.972 | 🏁 **carrera: ninguna responde (2 probadas)** |
| 19:21:04.977 | ⏹ la directa no dio imagen en 15 s |
| 19:21:10 → 19:22:23 | **8 conexiones más a la misma IP**, reintento 1/2, 2/2 |
| 19:22:23 → 19:23:03 | StreamResolver 20 s + WebView oculto 20 s para la misma url |

Es decir: la carrera hizo su trabajo (enterrada a los 15 s) y **el reproductor siguió
golpeando esa IP ~90 s más**. Eso es exactamente el punto 4 del pedido —cancelar las
perdedoras de verdad— pero en la otra mitad: la carrera desconectaba *sus* sondas, no la
petición del reproductor.

Y el otro canal, `live_tv_beinsport1` (19:18:28), es la otra cara: **sí hay Ready**
(19:19:08) gracias a que la API tardó 33 s y su ganadora entró *después* de que la carrera
muriera. Con la 7.39.12 esa ganadora habría entrado **en marcha** (punto 2), no 40 s tarde.

## Lo que cambia la 7.39.13

1. **`cortarLoQueSeEnterro(gen)`** — la carrera apunta qué url está arrancando
   (`urlDeLaFuente`, tomada de `urlEnReproduccion` al lanzar la carrera, que así también
   queda dentro de la carrera). Al cerrarse, si esa url está enterrada:
   `fuenteNativaEnMarcha = false`, `errorRefreshCount = MAX_REFRESH_RETRIES` (ni un
   reintento más) y se pasa a la siguiente fuente. Log:
   `⛔ la carrera enterró la fuente que estaba arrancando: se corta -> …`
2. Se documenta que la condición `!descartesDeLaCarrera.estaMuerta(urlEnReproduccion)` del
   reintento de arranque ya existía y no servía porque el descarte por conexión no se
   apuntaba; con la 7.39.12 (`esMuerteRotunda` incluye `"sin conexion"`/`"timeout"`) ahora sí.

Con esto, Argelia 1 en la 7.39.13: si la IP no conecta, la sonda la entierra a los **6 s**
(tope de conexión nuevo) y el reproductor se corta al cerrar la carrera en vez de gastar
90 s. Ahorro medido sobre este log: **~75 s por canal muerto**.

## Pruebas

`Carrera73912Test` +2 casos: `loQueLaCarreraEnterroSeCortaEnElReproductor` (existe el
método, apunta la url, usa el descarte, apaga el arranque, no deja reintentos) y
`elFalloDeConexionDelReproductorTambienEsMuerte` (con el mensaje exacto del logcat).
**Suite: 702 pruebas, 11 fallos heredados.** APK 24,6 MB, `aapt2`: `104` / `7.39.13`.

## Lo que sigue sin poder afirmarse

Que Argelia 1 abra. En este log las dos únicas opciones del canal eran un host que no
conecta y un dominio que no resuelve: con cualquier versión, ese canal no tiene por dónde
emitir. La API (que trae las proxadas `/p/…`) tampoco contestó a tiempo. Para saber si la
7.39.13 arregla los canales que **sí** tienen fuente buena, hace falta su logcat.
