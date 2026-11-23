# v7.39.9 — los chips: fuera «DL», «OTRA» y los nombres internos

Base: **v7.39.8** (versionCode 99) → **v7.39.9** (versionCode 100).

## Lo que pasaba

La v7.39.7 puso los chips en «1», «2», «3»… pero con una excepción: **se conservaba
cualquier etiqueta de 5 letras o menos**. La intención era no perder la calidad
(«720p»), y el efecto fue que se colaban las etiquetas que la app se inventa para uso
interno:

| etiqueta | de dónde viene | qué se veía |
|---|---|---|
| `DL` | el marcador `.LS.V2…description_DL_` | chip «DL» |
| `OTRA` | las opciones sin tipo del plan B | chip «OTRA» |
| `DLW` | embed del backup | chip «DLW» |
| `EMBEBIDA` | el tipo, no la calidad | chip «EMBEBIDA» |
| `description_M+_` | nombre interno del backup | chip largo |

Ahora que las opciones se ven todas (los arreglos de la 7.39.7), esos nombres
internos estorban en vez de ayudar: el usuario ya ve el servidor que es.

## Lo que hace ahora

`esCalidadDeVerdad()` es una **lista blanca**. Solo se conserva la etiqueta si dice una
resolución de verdad:

- `720p`, `1080p`, `480P`, `360p` (número + p/i/K)
- `4K`, `8K`
- `SD`, `HD`, `FHD`, `UHD`, `HQ`, `LQ` (con sufijos tipo `HD+`, `SD 16:9`)

Todo lo demás se numera: `1`, `2`, `3`… Y con un solo servidor, `Ver`.

## Dónde se aplica

Los tres caminos que llenan la fila pasan por la misma función, así que no hay forma de
colar una etiqueta por otro lado:

| camino | cuándo |
|---|---|
| al abrir el canal (`canal.options`) | siempre |
| al llegar las opciones de la API | a los ~200-800 ms |
| al entrar por Intent desde la lista | al elegir canal |

## Pruebas

| | tests | fallos |
|---|---|---|
| 7.39.5 original | 658 | 11 |
| 7.39.8 | 676 | 11 (los mismos) |
| **7.39.9** | **678** | **11 (los mismos)** |

Dos tests nuevos: uno comprueba que `DL`, `OTRA`, `DLW`, `EMBEBIDA`, `M+`, `LB`,
`Servidor 2`, `Ver` y vacío **se numeran**; el otro, que `720p`, `1080p`, `4K`, `SD`,
`HD`, `FHD` y `HD+` **se conservan**.
