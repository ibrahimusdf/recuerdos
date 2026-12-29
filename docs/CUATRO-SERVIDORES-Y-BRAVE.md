# Los 4 servidores de una película y el rescate en Brave

Pedido (2026-12-29): *«las películas tienen 4 servidores; si no se resuelve,
debemos mostrar los servidores para hacer play en browser, mejor Brave»*.

## Qué había y qué faltaba

- La lista inmediata de una película tenía **2 servidores** construidos con el
  `playId` (IMDb) del catálogo: embed69 y vidsrc.sh
  (`PelisServidores.servidoresDe`). Las series tenían 1 (vidsrc-tv).
- El código ya conocía los otros servidores: `M3u8PelisResolver` pedía
  `details.php` y el JSON trae un objeto `embeds` (`alt`, `alt1`, `alt2`,
  `alt3`)… pero **`extraerEmbedDelJson` se quedaba con el mejor y descartaba
  el resto**.
- Si ningún servidor resolvía, el diálogo enseñaba solo nombres y al tocar
  uno se reintentaba dentro de la app. **No había forma de abrir el embed en
  un navegador.**

No se inventó ninguna URL: los servidores 3 y 4 son los que el propio sitio
devuelve en `embeds`, y los dos primeros siguen saliendo del `playId`.

## Cambios

| Archivo | Cambio |
|---|---|
| `M3u8PelisResolver.java` | `extraerEmbedsDelJson`: parser del objeto `embeds` completo (orden, barras y unicode escapados, `&amp;`, llaves dentro de cadenas). `resolverServidores(id,se,ep)`: token + `details.php` -> el mapa nombre a URL. `descargarDetailsJson` compartido con `resolveM3u8`, que conserva su comportamiento (sigue devolviendo el mejor embed). |
| `PelisServidores.java` | `fusionar(destino, embedsDelSitio)`: suma los del sitio sin duplicar (ni por nombre visible ni por URL), con nombres por host (`Latino · Vimeus`, `Español/Inglés · VsEmbed`…) e idioma según la URL. |
| `PelisDetailActivity.java` | Si la cadena agota los servidores inmediatos, pregunta **una vez** al sitio, fusiona (2 → 4 en películas), prueba solo los nuevos y, si tampoco resuelven, el diálogo enseña **todos** y cada servidor ofrece «Reproducir en la app» o «Abrir en Brave» (o «Abrir en el navegador» si Brave no está). |
| `NavegadorExterno.java` (nuevo) | Detecta Brave (`com.brave.browser` / `_beta`), abre la URL fijando ese paquete y, si falla, deja que el sistema use su navegador/selector. Devuelve `false` sin navegador (la ficha avisa con un Toast). |
| `AndroidManifest.xml` | `<queries>` con los dos paquetes de Brave y un `VIEW` https: sin esto, Android 11+ puede dar falso negativo al detectar Brave. |
| `CuatroServidoresYBraveTest.java` (nuevo) | 14 tests JVM: parseo de los 4 embeds, escapes, fusión a 4 sin duplicar, nombres/idioma por host, texto Brave/navegador y contratos de fuente/manifiesto. |
| `tools/verificar_offline.py` | 4 invariantes nuevos (11/11 ahora). |

Flujo resultante en una película:

1. embed69 → vidsrc (inmediatos, sin red previa).
2. Si ninguno da stream: se piden los del sitio, se suman vimeus/vsembed…
   y se prueban los nuevos (con su propio presupuesto de 60 s).
3. Si tampoco: diálogo con los 4 servidores →
   reproducir en la app (resuelve y, si falla, WebView interna como antes)
   **o abrir en Brave** / navegador.

En series no cambia nada visible: siguen con vidsrc-tv y, si algún día la
cadena tuviera varios servidores, la misma consulta al sitio se aplicaría
con temporada/episodio.

## Verificación (medida aquí, sin JDK ni dispositivo)

- `java-parser`: **160/160 archivos Java** (main + tests) sin errores de
  sintaxis. (No es compilación: no hay `javac` en este entorno.)
- Simulación fiel del algoritmo de parseo+fusión en Python con los casos de
  `CuatroServidoresYBraveTest`: **14/14**.
- `python3 tools/verificar_offline.py`: **14/14**, invariantes **11/11**
  (negativo inyectado —quitar los paquetes de Brave del manifest— →
  exit 1; restaurado → exit 0).
- `python3 -m unittest discover -s tests_python`: **Ran 11, OK** (2 omitidas
  que necesitan JDK o el ZIP del autor, como siempre).
- Contratos anteriores intactos: `resolverConLimite(url, 35_000)` ×2, sin
  `25_000`, sin reintento tras timeout; `PelisServidoresTest` y
  `PlayIdDelCatalogoTest` no cambian (la lista síncrona sigue teniendo 2).

## Pendiente (máquina con JDK 17 + SDK 36 / dispositivo)

1. `./gradlew :app:testDebugUnitTest` — ejecutar por fin la suite JVM
   (744 casos `@Test`, incluidos los 14 nuevos).
2. En dispositivo: película real → forzar que embed69/vidsrc no resuelvan →
   debe consultar al sitio, sumar vimeus/vsembed y, al fallar todo, mostrar
   el diálogo con los 4 y la opción «Abrir en Brave».
3. Confirmar que la forma actual de `details.php` sigue trayendo `embeds`
   con esas claves y que Brave se detecta con el `<queries>` nuevo.
