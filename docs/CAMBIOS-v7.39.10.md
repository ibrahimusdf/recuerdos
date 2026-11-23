# v7.39.10 — la «leña blanca», ahora sí (por la red, no por el texto)

Base: **v7.39.9** (versionCode 100) → **v7.39.10** (versionCode 101).

## Mi error en la 7.39.8

Lo detecté leyendo el **texto** de la página. En tu logcat de la 7.39.9 el mensaje
`⚪ embed BLOQUEADO` **no aparece ni una vez**: no disparó nunca.

La razón es de diseño: lo que se carga en el marco es **nuestro** HTML, que mete el
embed en un `<iframe>`. La página de bloqueo de Cloudflare ocurre **dentro del
iframe**, que es de otro dominio, y la política de mismo origen impide leer su
contenido desde el padre. Leíamos siempre «cargando…». El detector era correcto y
estaba bien probado… contra un HTML que en el móvil nunca llega.

## Lo que sí llega: la red

Cuando el iframe responde 403, el `WebViewClient` **sí** lo ve, aunque no pueda leer
su contenido. Ahora `onReceivedHttpError` corta ahí:

- Solo cuenta la **petición principal** (`isForMainFrame`): un 403 de un anuncio
  dentro de la página no puede tumbar un vídeo que está emitiendo.
- Códigos: **403** (Cloudflare), **401** (sesión) y **451** (bloqueo legal). Un 404
  no: eso es un servidor roto, que el plan B ya sabe tratar.
- Si aún no hay imagen: se retira el marco y se salta al siguiente servidor en 150 ms,
  por el mismo camino que usa el vigilante de los 30 s.

En el log se verá:

```
⚪ embed BLOQUEADO (HTTP 403) en https://... — no es vídeo: se pasa al siguiente
```

El detector de texto de la 7.39.8 se queda como segunda red, por si el bloqueo llega en
la página de arriba (sin iframe), pero el caso real lo cubre la red y además llega antes.

## Ficheros tocados

| fichero | qué |
|---|---|
| `PlayerActivity.java` | `onReceivedHttpError` en el cliente del WebView, `esBloqueoHttp()` (pura) |
| `PaginaDeBloqueoTest.java` | un test más: qué códigos cuentan y cuáles no |
| `app/build.gradle` | `versionCode 101`, `versionName "7.39.10"` |

## Pruebas

| | tests | fallos |
|---|---|---|
| 7.39.5 original | 658 | 11 |
| 7.39.9 | 678 | 11 (los mismos) |
| **7.39.10** | **679** | **11 (los mismos)** |

El test nuevo comprueba los dos lados: que 403/401/451 **en la petición principal**
cortan, y que un 403 de un anuncio, un 404 o un 200 **no**.

## Cómo comprobarlo en el móvil

Abre un canal que dé el blanco y busca en el logcat `embed BLOQUEADO`. Si sale y pasa
al siguiente en menos de un segundo, está resuelto. Si **no** sale y siguen los 30 s de
blanco, entonces el bloqueo no está dando 403 a la petición principal y hay que mirar
otra señal — pero eso ya sería otro diagnóstico, no este.
