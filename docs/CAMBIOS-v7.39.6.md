# v7.39.6 — las fuentes de canales de belkafut

Base: **v7.39.5** (versionCode 96) → **v7.39.6** (versionCode 97).
Pedido: *«agregale las fuentes de canales de belkafut»*.

Los canales tenían que **sumarse** al catálogo (no ser un respaldo que aparece solo
cuando todo lo demás falla) y **sin duplicar** los que ya están.

---

## 1. Por qué no se veían (el fallo de fondo)

En la 7.39.5, `AutoCanales.recorrer()` pide la cadena de fuentes y **se para en la
primera que responde** (`return` dentro del bucle). La primera es el catálogo remoto
(`pages.dev/canales/pequena.json`), que **solo trae canales de Drama**
(`dramalive://`). Así que `data_unificado.json` —los canales que **no** son de Drama:
HBO, Cartoon Network, CNN, BBC, ESPN…— solo se leía si **todas** las demás fuentes
fallaban. En la práctica, nunca.

Poner belkafut «detrás de la ganadora» no bastaba: el `return` ya había salido.

## 2. Qué hace ahora

1. La cadena funciona igual: una sola fuente para lo que es Drama (rápido).
2. Cuando una fuente gana, se lanza **aparte y en paralelo** `canalesBelkafut()`:
   descarga `data_unificado.json` (con caché de 12 h como respaldo), se queda con los
   canales de **URL `http(s)` directa** (los `dramalive://` se quedan con la fuente que
   ganó) y los **suma**.
3. `conBelkafut(base, extra)` es la fusión: **Drama primero, en su orden**, y detrás los
   de belkafut **que no estaban ya** (por URL). Si no aporta nada, no se toca la rejilla.
4. Está enganchado en los **cinco** puntos donde `recorrer()` entrega lista (texto
   pegado, panel Xtream, caché fresco, descarga y caché viejo), y `Fuente.esBelkafut()`
   evita pedir el fichero dos veces cuando la ganadora ya era belkafut.

Un canal con varios servidores sigue siendo **un canal con todas sus opciones**
(pedido 57), nunca varios canales.

### Un fallo que encontró el test

`esBelkafut()` buscaba `belkafut/data_unificado.json` seguido, pero la URL del respaldo
es `…/belkaperu/belkafut/refs/heads/main/data_unificado.json`: entre las dos partes está
`refs/heads/main/`. No reconocía su propio fichero y lo habría pedido dos veces.
Corregido y cubierto por test.

## 3. Ficheros tocados

| fichero | qué |
|---|---|
| `app/src/main/java/dza/fut/paipo/AutoCanales.java` | `canalesBelkafut`, `primeraUrlHttp`, `conBelkafut`, `sumarBelkafut`, `Fuente.esBelkafut`, enganche en `recorrer()` |
| `app/src/main/java/dza/fut/paipo/DramaResolucion.java` | **faltaba `import androidx.annotation.NonNull`**: el zip de la 7.39.5 **no compilaba** |
| `app/src/test/java/dza/fut/paipo/BelkafutEnLaRejillaTest.java` | **nuevo**, 6 tests de la fusión |
| `app/src/test/java/dza/fut/paipo/EstrategiaDeLaReferenciaTest.java` | no compilaba: `x.http != null` sobre un `int` |
| `app/src/test/java/dza/fut/paipo/BucleDeAvisosTest.java` | no compilaba: `PlayerActivity.MAX_REFRESH_RETRIES` es `private` |
| `app/build.gradle` | `versionCode 97`, `versionName "7.39.6"` |

## 4. Estado de las pruebas (medido, no estimado)

| | tests | fallos |
|---|---|---|
| 7.39.5 original (zip tal cual + los 2 tests arreglados para que compile) | 658 | 11 |
| **7.39.6** | **664** | **11 (los mismos)** |

Los 11 fallos **ya estaban en la 7.39.5** y no son de esta entrega: tests escritos
contra otra versión del código (p. ej. `DramaResolucionTest` espera 8 marcadores y el
código devuelve 2; `PlayerActivityTest` espera otro texto de diagnóstico). Los 6 tests
nuevos pasan.

**No los he "arreglado" cambiando los asserts a lo que devuelve el código**: eso sería
maquillar. Quedan declarados como deuda.

## 5. Del lado del catálogo publicado

Los canales externos de belkafut tampoco llegaban al JSON de
`pelislatino-canales.pages.dev`. En el colector había cuatro fallos encadenados:
el id se calculaba por URL (un canal con 3 servidores eran 3 canales), los grupos se
traducían al español y el catálogo los tiene en inglés (ninguno coincidía), la fusión
los mandaba al final donde el tope los cortaba, y la cuota estaba mal calculada
(metía 600 externos de 600). Corregido y medido:

| alcance | canales | externos | % |
|---|---|---|---|
| corto | 600 | 54 | 9 % |
| latam | 2.500 | 227 | 9 % |
| global | 12.000 | 362 | 3 % |

691 servidores → **460 canales** (110 con varios servidores) → **388 publicables** (los
que ya están en Drama no se repiten). Repartidos por sus pestañas, y de una muestra de
30 de los que caen en el alcance corto, **29 emiten**.

En la app esos canales llegan por las dos vías —el catálogo remoto, que ya los lleva, y
`data_unificado.json`— y no se duplican.
