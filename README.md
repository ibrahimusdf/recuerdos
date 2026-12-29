# PelisLatino Android — v7.39.15 (solo código)

Aplicación Android (`dza.fut.paipo`) de catálogo de películas/series y canales en
vivo. `versionCode 106` · `versionName 7.39.15` · `minSdk 30` · `targetSdk 34` ·
`compileSdk 36`. Todo el código y la documentación están en español.

Este repositorio se creó a partir del ZIP
`PelisLatino-Android-v7.39.15-SOLO-CODIGO-v7.39.15-SIN-APK.zip` de Google Drive.
**No incluye el APK**: se construye con Gradle/Android Studio.

## Estructura

| Ruta | Contenido |
|---|---|
| `app/src/main/java/dza/fut/paipo/` | 71 clases Java de la app |
| `app/src/main/assets/catalogo/` | 272 JSON: `indice.json` + 271 categorías (15 299 canales de semilla) |
| `app/src/main/assets/drama_auto.js` | captador/resolvedor DramaLive inyectado en el WebView |
| `app/src/main/res/` | layouts, drawables, valores, XML del manifest |
| `app/src/test/java/` | 89 clases de tests JUnit (744 casos) |
| `tests_python/` | suite Python sin dependencias (contratos del asset + criptografía) |
| `tools/` | utilidades Python/Node: AES puro, DramaLink, puentes, verificador de streams |
| `docs/` | bitácoras de cambios v7.38.x/v7.39.x y repros ejecutables `.mjs` |
| `tools/verificar_offline.py` | **batería de comprobaciones que no necesita Android ni red** |

## Cómo compilar (en tu PC / Android Studio)

1. Android Studio con **JDK 17** y **Android SDK 36** instalados.
2. Crea tu `local.properties` con `sdk.dir=/ruta/a/Android/Sdk` (está en
   `.gitignore`: es específico de cada máquina y **no se versiona**).
3. `./gradlew :app:assembleDebug` → APK en `app/build/outputs/apk/debug/`.
4. Tests JVM: `./gradlew :app:testDebugUnitTest` (requiere descargar dependencias
   de Maven/Google; no es posible dentro de este sandbox sin SDK ni acceso a esos
   repositorios).

## Cómo verificar SIN Android (lo que sí se ejecuta aquí)

```bash
# 1) Batería offline: JSON, XML, JS, Python, recursos R.*, manifiesto, seguridad
python3 tools/verificar_offline.py

# 2) Suite Python del repo (contratos del asset + AES/CryptoJS + repros Node)
python3 -m unittest discover -s tests_python -v

# 3) Autotests de las herramientas
python3 tools/dramalink.py verificar
python3 tools/drama-live.py verificar
python3 tools/drama-extraer.py verificar

# 4) Sintaxis de los 28 scripts JS/MJS
for f in $(find . -name '*.js' -o -name '*.mjs'); do node --check "$f"; done
```

`tools/verificar_offline.py` usa **solo la librería estándar de Python** y sale con
código 0 si todo está verde; con `--json` emite el detalle de cada comprobación.

## Mejoras aplicadas sobre el ZIP original

Ver `docs/ANALISIS-Y-MEJORAS-v7.39.15.md`. Resumen:

- Repo limpio: `.gitignore`, `local.properties` fuera, nombre de proyecto corregido
  y README real (antes era `# recuerdos`, 12 bytes).
- **3 repros Node arreglados** para Node ≥ 21 (`globalThis.navigator` es de solo
  lectura): `docs/cosecha_repro.mjs`, `docs/crypto_interop.mjs`,
  `docs/glbr_seed_repro.mjs`.
- **Suite Python actualizada** a la arquitectura v7.39.15 (el captador headless
  vive en `DramaFondo`, ya no hay salto al captador visible): T03 y T09 dejaron de
  fallar por literales obsoletos de v3.2.x.
- **Seguridad**: `FileProvider` ya no expone la raíz del almacenamiento externo y
  las `SharedPreferences` con sesión/credenciales quedan excluidas de las copias
  en la nube y de la transferencia entre dispositivos.
- `tools/aes_bloque.py`: definición duplicada eliminada; `tools/drama-e2e.py` ya no
  revienta al importar si falta el fichero TS de la máquina del autor.
- CI nueva (`.github/workflows/verificar.yml`) que corre la batería offline en cada
  push.
- **Resolver de películas** (`docs/RESOLVER-PELICULAS-ARREGLO.md`): filtro de falsos
  por segmento delimitado, desescapado `\ /` y desempaquetado del player, puente
  WASM sin exigir `master.m3u8`, puertos conservados y límite de 35 s sin reintento
  tras timeout.
- **4 servidores y rescate en Brave** (`docs/CUATRO-SERVIDORES-Y-BRAVE.md`): si los
  servidores inmediatos (embed69/vidsrc) no resuelven, se consultan los embeds que
  el sitio declara (vimeus Latino, vsembed…), se suman sin duplicar, se prueban, y
  si tampoco van el diálogo los muestra para reproducir en la app o abrirlos en
  Brave (o en el navegador predeterminado).

## Riesgo conocido (documentado, no cambiado)

`PlayerActivity.configurarSSLInseguroUniversal()` instala un `TrustManager` que
acepta cualquier certificado y un `HostnameVerifier` que acepta cualquier host,
como **defaults globales de `HttpsURLConnection`**. Es una decisión deliberada
para reproducir streams de terceros con TLS roto, pero debilita también el resto
de conexiones HTTPS de la app. Se documenta en el análisis; cambiarlo exige
probar en dispositivo real con la batería de canales, que aquí no es posible.
