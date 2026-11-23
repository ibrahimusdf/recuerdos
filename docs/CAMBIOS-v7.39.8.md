# v7.39.8 — la «leña blanca»: la página de bloqueo de Cloudflare

Base: **v7.39.7** (versionCode 98) → **v7.39.8** (versionCode 99).

## Lo que es

No era un vídeo en blanco ni un fallo del reproductor. En la captura que mandaste,
abriendo «Bein S. 2», lo que se ve dentro de la pantalla es esto:

```
Error HTTP 403
Ray ID: {{.RayID}}
2026-11-18 00:47:36 UTC
Website Access Blocked
... blocked due to Terms of Service violations
```

Es **la página de error de Cloudflare**, cargada dentro del WebView en lugar del
reproductor. Su cuerpo es casi blanco (`#e8f0e8`) y ocupa media pantalla: de ahí el
nombre. El detalle que la delata es el `{{.RayID}}` **sin sustituir**: es una plantilla
que no llegó a renderizar.

## Por qué a veces sí y a veces no

Eso es lo que te pasaba: «a veces solo sale la leña blanca, después funciona normal».

- El canal tiene varios servidores y un embed falla por bloqueo (403) mientras los otros
  emiten.
- La app **no sabía distinguir** esa página de un embed que todavía está cargando: el
  vigilante de los 15 s miraba si había peticiones de vídeo, no lo que había en pantalla.
  Al no verlas, decía «15 s sin vídeo; se le dan 15 s más» y esperaba otros 15.
- Resultado: **~30 s de blanco**, y solo al final pasaba al siguiente servidor — que
  funcionaba. De ahí la sensación de «después funciona normal».

## Lo que hace ahora

`onPageFinished` lee el texto de la página. Si es un bloqueo
(`esPaginaDeBloqueo`, que reconoce «Website Access Blocked», «Access blocked», el
`{{.RayID}}` de la plantilla, «Error HTTP 403» + «access», y su variante en español),
**no espera los 30 s**: retira el marco y salta al siguiente servidor en 150 ms.

El salto usa el **mismo camino** que el vigilante de los 30 s
(`saltarAlSiguienteServidor()`, extraído para eso): apunta el fallo del servidor en la
memoria del canal y pasa al siguiente. No hay una segunda versión de la lógica que se
pueda desincronizar.

En el log se verá:

```
⚪ embed BLOQUEADO (403/Cloudflare) — no es vídeo: se pasa al siguiente
plan B: probando -> DIRECTA → ...
```

## Ficheros tocados

| fichero | qué |
|---|---|
| `PlayerActivity.java` | `esPaginaDeBloqueo()` (pura), `onPageFinished` del WebView, `saltarAlSiguienteServidor()` extraído |
| `PaginaDeBloqueoTest.java` | **nuevo**, 5 tests con el HTML real de la captura |
| `app/build.gradle` | `versionCode 99`, `versionName "7.39.8"` |

## Pruebas

| | tests | fallos |
|---|---|---|
| 7.39.5 original | 658 | 11 |
| 7.39.7 | 671 | 11 (los mismos) |
| **7.39.8** | **676** | **11 (los mismos)** |

Los 5 tests nuevos pasan, incluido el de que un reproductor normal **no** se confunda
con un bloqueo (un pie de página que mencione «Cloudflare» no tumba el embed).

## Lo que no puedo afirmar

Que el bloqueo desaparezca del todo: si Cloudflare bloquea la IP del móvil, ese
servidor no va a emitir por mucho que se detecte. Lo que cambia es que la app **deja de
gastar 30 s mirando la página del bloqueo** y pasa al servidor que sí emite.
