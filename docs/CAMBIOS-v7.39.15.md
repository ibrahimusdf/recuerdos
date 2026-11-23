# PelisLatino 7.39.15 — más rápido, y los canales que faltaban

`versionCode 106` · `versionName 7.39.15` · sobre la 7.39.14 (code 105)

Dos pedidos: **«que funcione bien y más rápido posible»** y **«recuperar todos los
canales; no encuentro National Geographic Wild pero sí existe»**.

## 1. National Geographic Wild existía… y la app lo tiraba

El canal está en el catálogo que va **dentro del APK** (`assets/catalogo/cat/osn.json` →
`live_tv_live_tv_natgeowild`, y diez variantes por país). Pero la rejilla se armaba así:

```java
java.util.List<Canal> remoto = CatalogoRemoto.aCanales(contexto);
if (!remoto.isEmpty()) { out.addAll(remoto); return out; }   // ← aquí moría la semilla
```

En cuanto había copia remota en disco, **la semilla empaquetada se descartaba entera**.
Medido hoy con los tres alcances reales:

| alcance | canales | canales «Nat Geo» | Nat Geo Wild |
|---|---|---|---|
| corto | 600 | 2 | **0** |
| latam (el de un móvil en español) | 2 500 | 2 | **0** |
| global | 12 000 | 12 | 2 |
| **semilla del APK** | **15 299** | **31** | **12** |

Un usuario en español con alcance `latam` **no podía ver Nat Geo Wild nunca**, por mucho
que el canal estuviera en su propio APK.

**Ahora (`FusionRejilla.sinPerderNinguno`):** remoto primero (fresco, en su orden) + lo de
la semilla que el remoto no trae, sin duplicar por nombre normalizado. Resultado medido
con los datos reales: **2 500 → 15 170 canales**, y **31 canales de Nat Geo**, incluidos
`National Geographic Wild (Bulgaria/Russia/Turkiye/US HD East/Poland/India/Ukraine/
Hungary/Czech/Romania)`.

### Y si el que toca está caído, se prueba su hermana

Hoy `live_tv_live_tv_natgeowild` devuelve **0 emitiendo** (su marcador da 404, como el de
Argelia 1 antes). Antes de rendirse con un aviso, la app busca en la rejilla la **familia**
del canal —el nombre sin el paréntesis del país— y prueba una variante que el proveedor
tenga levantada:

```
👪 el canal no emite: se prueba su hermana «National Geographic Wild (Bulgaria)»
```

Una sola vez por canal, marcada como probada (nada de bucles), y por el mismo camino que
el zapeo. `familiaDelCanal("National Geographic Wild (Bulgaria)")` → `national geographic wild`;
los nombres de una sola palabra no tienen familia, para no emparejar «ESPN» con «ESPN2».

## 2. Más rápido: no volver a preguntar lo que ya se sabe

Medido hoy contra el backend real:

| qué | tiempo |
|---|---|
| `/opciones/…/live_tv_aljeria1` con Render **dormido** | **12,36 s** |
| el mismo, **caliente y lento** | **11,7 s** |
| el mismo, caliente normal | 0,08 s |
| `/temas/…` (catálogo de temas) | 43 s |
| la proxada `/p/…/0.m3u8` | **0,3 s** |

Dos arreglos:

1. **Caché de opciones por canal (10 min, `ApiDrama.VIGENCIA_MS`).** Al abrir un canal que
   ya se consultó hace poco, sus servidores salen del disco **al instante** y la carrera
   arranca ya (`arrancarCarreraConLoGuardado`); la consulta fresca entra después y se suma
   a la carrera en marcha si trae algo nuevo (v7.39.12). Si la red falla, se usan las
   guardadas en vez de quedarse sin nada.
2. **La paciencia de 70 s solo si el host está dormido de verdad.** Antes el tope de
   despertar (45 s) se gastaba a ciegas; ahora se sondea `/version.json` (512 B, estático)
   con 2 s: si contesta, el host está despierto y la consulta va con su tope normal.

Nada de esto cambia lo que se reproduce: mismos servidores, mismas reglas.

## Pruebas

`RapidoYTodosLosCanalesTest` (10 casos): la semilla no se pierde, sin duplicar, la base
rellena, las 10 variantes de Nat Geo Wild sobreviven, vigencia de la caché, caché sin
contexto, y la familia de canales (con los nombres reales).
**713 pruebas, 11 fallos heredados.** APK 24,6 MB, `aapt2`: `106` / `7.39.15`.

## Lo que no puedo afirmar

Que Nat Geo Wild **emita** ahora mismo: el proveedor lo tiene con 0 opciones emitiendo.
Lo que sí está garantizado es que el canal **aparece** en la rejilla y que, si su hermana
emite, la app salta a ella en vez de decir «prueba otro canal». Igual que Argelia 1: el
canal existe, y ahora la app lo ve.
