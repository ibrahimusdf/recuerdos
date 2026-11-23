# v7.39.11 — la «leña blanca»: la API ya lo sabía

Base: **v7.39.10** (versionCode 101) → **v7.39.11** (versionCode 102).

## Lo que dice tu logcat (7.39.10, beIN 1)

```
· [3] embed http=403 emite=false -> https://ordernap.net/e/z7iiiknxnuqjk
· [6] embed http=403 emite=false -> https://quotarevival.net/e/yxtmusy4xj8tj
```

**La API ya había comprobado ese embed y decía 403, «emite: false».** La app lo leyó,
lo apuntó en el log… y **lo pintó igual** en la ventana. El resultado es la página de
bloqueo de Cloudflare en pantalla durante 30 s: la «leña blanca».

Y mi detector de la 7.39.10 tampoco podía dispararse, por un detalle que se me escapó:
filtré por `isForMainFrame()`, pero **el embed va dentro de un `<iframe>`**, así que
desde ese WebView su petición **no** es la del marco principal. El filtro la tiraba.

## Lo que hace ahora (tres cosas)

1. **No se pinta un embed que la API descartó.** `laApiLoDescarto()`: si el tipo es
   embebida/página y la API dio **403, 401 o 451**, o dijo **`emite: false`**, ese
   servidor no se abre; se apunta el fallo y se pasa al siguiente. Las **directas**
   nunca se descartan así (la API se equivoca con ellas; es lo que arregló la v7.38.9).

2. **El filtro de red ya no tira el caso real.** Un 403 cuenta si es de la petición
   principal **o** si no es publicidad ni un estático. Se descartan expresamente
   `doubleclick`, `googlesyndication`, `adsco`, `propellerads`, `analytics`… y lo que
   termina en `.png/.css/.woff` — un 403 ahí no impide ver el vídeo.

3. `DramaResolucion.Opcion` ahora **lleva** `http` y `emite`, y `ApiDrama` los rellena
   al construir las opciones. Antes esa información se perdía entre la API y el
   reproductor.

En el log se verá:

```
⚪ descartado por la API (http=403) — no se pinta el embed: siguiente servidor
```

## Ficheros tocados

| fichero | qué |
|---|---|
| `PlayerActivity.java` | `laApiLoDescarto()`, `esSubrecursoDeAnuncio()`, `esSubrecursoEstatico()`, corte en `probarServidor()`, filtro de red corregido |
| `DramaResolucion.java` | `Opcion.http` / `Opcion.emite`; `deApi(...)` extendido |
| `ApiDrama.java` | arrastra `http` y `emite` de la API |
| `PaginaDeBloqueoTest.java` | 3 tests más, con los datos reales de tu log |
| `app/build.gradle` | `versionCode 102`, `versionName "7.39.11"` |

## Pruebas

| | tests | fallos |
|---|---|---|
| 7.39.5 original | 658 | 11 |
| 7.39.10 | 679 | 11 (los mismos) |
| **7.39.11** | **682** | **11 (los mismos)** |

## Cómo comprobarlo

Abre beIN 1 o el canal donde salía el blanco. En el log tiene que salir
`⚪ descartado por la API (http=403)` y el canal debe pasar al siguiente servidor
**sin** enseñar la página de Cloudflare. Si aún se ve el blanco, dime qué sale en el
log en ese momento: con eso sé si el embed venía sin datos de la API o si el bloqueo
llega por otra vía.
