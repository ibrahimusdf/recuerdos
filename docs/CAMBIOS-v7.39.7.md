# v7.39.7 — YouTube fuera, los servidores de la API de vuelta, chips «1 2 3»

Base: **v7.39.6** (versionCode 97) → **v7.39.7** (versionCode 98).

Tres fallos que salieron en tu prueba con el logcat:

---

## 1. YouTube ya no es una opción

**Lo que salía en tu logcat (14:51:10):**

```
servidores del canal: 3 · útiles 2
   · EMBEBIDA → https://www.youtube.com/@beINSPORTS/live
   · DIRECTA  → http://135.125.109.73:9000/beinsport4_.m3u8
   · MARCADOR → http://.LS.V2...
```

Y cuando tocaba el turno del YouTube:

```
plan B: probando -> EMBEBIDA → https://www.youtube.com/@beINSPORTS/live
plan B: 15 s sin vídeo; se le dan 15 s más antes de cambiar     ← 30 s tirados
plan B: el embed no arranca ni con 30 s -> siguiente servidor
```

**Por qué pasaba:** la app ya tenía `esPaginaDePortal()`, que conoce YouTube, Vimeo,
Dailymotion, Twitch, Facebook y los portales árabes. Pero solo la usaba
`planDeAtaque`. Ni `opciones()` ni `utiles()` la llamaban, así que el portal entraba en
la lista que ve el usuario y en la que recorre el plan B.

**Ahora:** `utiles()` descarta portales, y `opciones()` va acompañada de
`sinPortales()`. Se filtra por la **forma de la URL**, no por la etiqueta: una opción
puede venir marcada EMBEBIDA y ser un portal, o al revés.

## 2. Los servidores de la API vuelven a la fila

**Lo que se veía:** solo `servidor 1/1`. Las opciones que la API devuelve entraban al
plan B (`api: plan B ampliado a N opciones`) pero **nunca a la tira de chips**: la
fila se pintaba solo con `canal.options`.

**Ahora:** cuando la API responde, `añadirServidoresDeLaApi()` mete sus opciones en la
fila —sin duplicar, sin mover el que está sonando y sin portales— y repinta los chips.
El log lo dice:

```
api: +3 servidores a la fila (total 4)
```

## 3. Chips «1», «2», «3» en vez de «Servidor 1»

`FuenteCanales.sanear()` ponía `"Servidor " + (i+1)`. En una fila de 6 chips no cabía.
Ahora la etiqueta es el número, con dos excepciones razonables:

- **Un solo servidor** → `Ver` (como estaba).
- **Calidad corta** (`720p`, `HD`, `SD`) → se conserva, porque es información útil y
  ya es corta. Lo largo (`EMBEBIDA DLW`, `description_M+_`) se numera.

La numeración se **recalcula sobre el total real** cada vez que se pintan: si la API
añade 3 servidores después, los números quedan 1…N, no 1…M con huecos.

## 4. Ficheros tocados

| fichero | qué |
|---|---|
| `DramaResolucion.java` | `sinPortales()` nuevo; `utiles()` descarta portales |
| `PlayerActivity.java` | `añadirServidoresDeLaApi()`, `etiquetaDeServidor()` (estática y pura), renovado el pintado de chips |
| `ServidoresDeLaApiYPortalesTest.java` | **nuevo**, 7 tests |
| `app/build.gradle` | `versionCode 98`, `versionName "7.39.7"` |

## 5. Pruebas

| | tests | fallos |
|---|---|---|
| 7.39.5 original | 658 | 11 |
| 7.39.6 | 664 | 11 (los mismos) |
| **7.39.7** | **671** | **11 (los mismos)** |

Los 7 tests nuevos pasan (`ServidoresDeLaApiYPortalesTest`: 7/7). Los 11 fallos siguen
siendo los que **ya venían en el zip de la 7.39.5** —tests escritos contra otra versión
del código—; están declarados en `CAMBIOS-v7.39.6.md` y no los toco a base de cambiar
los asserts.

## 6. Una cosa que el logcat deja clara y NO arreglo aquí

`Drama v7.38.6 (code 85)` en el log significa que **el APK que estabas probando es de
la 7.38.6**, no de la 7.39.x: esa línea imprime `BuildConfig.VERSION_NAME`. Las capturas
de beIN/MBC que mandaste, por tanto, son del comportamiento de la 7.38.6. Los tres
arreglos de arriba se aplican a lo que se ve ahí, pero la confirmación tiene que salir
de instalar este 7.39.7 (`Drama v7.39.7 (code 98)` en el log).
