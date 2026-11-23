package dza.fut.paipo;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * v7.39.15 — resolución de canales <b>dentro de la app</b>, sin proxy ni API propia.
 *
 * <p>Hasta ahora la app sólo sabía pedirle a un servidor nuestro {@code /opciones} y
 * {@code /p/…m3u8}. Eso funcionaba pero tenía cuota y seguía siendo un backend: el
 * movil dependía de él para cada manifest y cada segmento. Este cliente hace EXACTAMENTE
 * lo que hacía ese backend, pero en el proceso de la app:</p>
 *
 * <ol>
 *   <li>{@code POST glasbi} a {@link #API_BASE} con el sobre cifrado de {@link DramaSesion}
 *       (AES-128-CBC, clave {@code 43fc9b1a3f854049}).</li>
 *   <li>Las opciones de {@code live.url} y {@code live.backup} se trocean por {@code -;-};
 *       los marcadores {@code .LS.} se resuelven con {@code POST} a {@link #API_REDIRECT}.</li>
 *   <li>Cada URL final se comprueba con su User-Agent y Referer (los mismos que el
 *       proveedor devuelve). Las que devuelven {@code #EXTM3U} van primero.</li>
 *   <li>Se entregan como {@link DramaResolucion.Opcion} DIRECTA: ExoPlayer pide el
 *       manifiesto y los segmentos con esas cabeceras, y {@link DramaSwapDataSource}
 *       aplica el swap {@code k9x_ → ""} como ya hacía con el proxy.</li>
 * </ol>
 *
 * <p>No hay hilos propios: se llama siempre desde el hilo de fondo que ya usa
 * {@code PlayerActivity.pedirOpcionesALaApi()}. Los métodos puros (troceado,
 * clasificación y conversión a opciones) son testeables sin red.</p>
 */
final class ApiDramaLocal {

    /** API del proveedor (NO es nuestra: es la misma que usaba el sitio web). */
    static final String API_BASE = "https://li0.highperformanceconnect.shop/api/live/livedrama/v13.0.0/";
    /** Redirector {@code glbr}: convierte un marcador {@code .LS.} en URL + cabeceras. */
    static final String API_REDIRECT = "https://re0.highperformanceconnect.shop/redirect/glbr";
    /** El proveedor exige este valor dentro del sobre, aunque hablemos con li0. */
    static final String MAIN_SERVER = "https://main.fastconnections.online/api/live/livedrama/v13.0.0/";
    static final String CODIGO_POR_DEFECTO = "232425";

    private static final String UA = "Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final String APP_COUNT = "{\"runCount\": 1, \"adsLoaded\": 1, "
            + "\"adsShowed\": 1, \"adsFailed\": 1}";
    private static final long VIGENCIA_MS = 10L * 60L * 1000L;
    /** v7.39.15-speed — lo resuelto sobrevive al reinicio de la app (30 min). */
    private static final long VIGENCIA_DISCO_MS = 30L * 60L * 1000L;
    private static final String PREFS_NAME = "drama_local_cache_v1";
    private static SharedPreferences PREFS;
    /**Para el log: de dónde salió la última respuesta.*/
    static volatile String ultimoOrigen = "red";
    private static final int TOPE_LECTURA = 64 * 1024;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String DISPOSITIVO = UUID.randomUUID().toString();
    private static final String USUARIO = System.currentTimeMillis() + "_notloggedin.com_dramalive3";
    private static final Map<String, Cache> CACHE = new LinkedHashMap<>();

    private ApiDramaLocal() { }

    /** Llamado desde el player: activa la caché de disco. En tests JVM no hace nada. */
    static void inicializar(Context ctx) {
        if (ctx == null) return;
        try {
            PREFS = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            PREFS = null;
        }
    }

    /** Cache en memoria del proceso: abrir el mismo canal dos veces no repite 4 POST. */
    private static final class Cache {
        final long cuando;
        final List<Fila> filas;
        final boolean desdeDisco;
        Cache(long cuando, List<Fila> filas, boolean desdeDisco) { this.cuando = cuando; this.filas = filas; this.desdeDisco = desdeDisco; }
    }

    /** Una opción tal como la da el proveedor, antes de resolver marcadores. */
    static final class Cruda {
        final int n;
        final String url;
        final String agente;
        final String tipo;
        final Map<String, String> cabeceras = new LinkedHashMap<>();
        JsonObject json;
        Cruda(int n, String url, String agente, String tipo) {
            this.n = n;
            this.url = url;
            this.agente = agente;
            this.tipo = tipo;
        }
    }

    /** Resultado de la resolución: una opción ya jugable y con su estado medido. */
    static final class Fila {
        final int n;
        final String origen;
        String tipo;
        String url = "";
        String ua = "";
        String referer = "";
        String mediatype = "";
        String content_type = "";
        String error = "";
        int http = 0;
        boolean emite = false;
        boolean hls = false;
        long ms = 0;
        final Map<String, String> cabeceras = new LinkedHashMap<>();
        JsonObject swap;
        Fila(int n, String origen, String tipo) {
            this.n = n;
            this.origen = origen;
            this.tipo = tipo;
        }
    }

    /** Lo que devuelve la sonda HTTP de una URL. */
    private static final class Prueba {
        final boolean ok;
        final int status;
        final boolean hls;
        final String contentType;
        final String error;
        Prueba(boolean ok, int status, boolean hls, String contentType, String error) {
            this.ok = ok;
            this.status = status;
            this.hls = hls;
            this.contentType = contentType;
            this.error = error;
        }
    }

    // ─────────────────────────── sobre cifrado ───────────────────────────

    /** El sobre que exige el servidor: metadatos del dispositivo + el FG Code. */
    static JsonObject payload(String fg, JsonObject extra) {
        JsonObject p = new JsonObject();
        p.addProperty("user_id", USUARIO);
        p.addProperty("device_id", DISPOSITIVO);
        p.addProperty("device_api", "chrome/131.0.0.0");
        p.addProperty("version_name", "web_241");
        p.addProperty("language", "en");
        p.addProperty("timezone", "UTC");
        p.addProperty("device_type", "phone");
        p.addProperty("os_platform", "web");
        p.addProperty("os", "android");
        p.addProperty("KEY_ACTIVATED_TYPE", fg == null || fg.trim().isEmpty()
                ? CODIGO_POR_DEFECTO : fg.trim());
        p.addProperty("store", "web");
        p.addProperty("isStoreVersion", true);
        p.addProperty("isPremium", false);
        p.addProperty("isCoupon_active", false);
        p.addProperty("hideAds", false);
        p.addProperty("appCount", APP_COUNT);
        p.addProperty("mainServer", MAIN_SERVER);
        if (extra != null) {
            for (Map.Entry<String, JsonElement> e : extra.entrySet()) p.add(e.getKey(), e.getValue());
        }
        return p;
    }

    private static JsonObject post(String url, String fg, JsonObject extra) throws Exception {
        String alambre = DramaSesion.alambre(payload(fg, extra));
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestMethod("POST");
        // v7.39.15-fix — el proveedor respondía en ~1,4 s pero un glbr lento
        // bloqueaba la carrera 13 s y la respuesta local llegaba descartada.
        con.setConnectTimeout(6000);
        con.setReadTimeout(10000);
        con.setDoOutput(true);
        con.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        con.setRequestProperty("User-Agent", UA);
        con.setRequestProperty("Origin", "https://web.dramalive.cc");
        con.setRequestProperty("Referer", "https://web.dramalive.cc/");
        byte[] datos = alambre.getBytes(StandardCharsets.UTF_8);
        con.setFixedLengthStreamingMode(datos.length);
        try (OutputStream os = con.getOutputStream()) { os.write(datos); }
        int st = con.getResponseCode();
        InputStream is = st >= 400 ? con.getErrorStream() : con.getInputStream();
        byte[] cuerpo = leer(is, 8 * 1024 * 1024);
        if (st < 200 || st >= 300) {
            throw new IOException("HTTP " + st + " · " + recorte(new String(cuerpo, StandardCharsets.UTF_8)));
        }
        // La respuesta viene en el mismo alambre: b64(ct):b64(iv). 201 es un OK aquí.
        String claro = DramaSesion.desalambre(new String(cuerpo, StandardCharsets.ISO_8859_1));
        if (claro == null) {
            throw new IOException("respuesta no reconocible: "
                    + recorte(new String(cuerpo, StandardCharsets.UTF_8)));
        }
        JsonElement e = JsonParser.parseString(claro);
        if (e == null || !e.isJsonObject()) throw new IOException("respuesta sin objeto JSON");
        JsonObject r = e.getAsJsonObject();
        int result = entero(r, "result", -1);
        if (result != 0) throw new IOException("result=" + result + " · " + texto(r, "message"));
        return r;
    }

    // ─────────────────────────── troceado (puro) ───────────────────────────

    /** {@code url} + {@code backup} del bloque {@code live} → opciones del proveedor. */
    static List<Cruda> trocear(JsonObject live) {
        List<Cruda> out = new ArrayList<>();
        if (live == null) return out;
        List<String> trozos = new ArrayList<>();
        trozos.add(texto(live, "url"));
        String backup = texto(live, "backup");
        if (backup != null && !backup.isEmpty()) {
            Collections.addAll(trozos, backup.split("-;-", -1));
        }
        int n = 0;
        for (String crudo : trozos) {
            if (crudo == null) continue;
            String t = crudo.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("{")) {
                JsonObject j = primerObjeto(t);
                if (j != null) {
                    String u = texto(j, "url").trim();
                    // Algunos "json" del proveedor traen código JS pegado: no es una URL.
                    if (urlValida(u)) {
                        Cruda c = new Cruda(n, u, texto(j, "agent"), tipoDe(u));
                        c.cabeceras.putAll(cabecerasDe(j));
                        c.json = j;
                        out.add(c);
                        n++;
                    }
                    continue;
                }
            }
            String[] partes = t.split(" -- ", -1);
            String u = partes[0].trim();
            if (!urlValida(u)) continue;
            String ag = partes.length > 1 ? partes[1].trim() : "redirect";
            out.add(new Cruda(n, u, ag, tipoDe(u)));
            n++;
        }
        return out;
    }

    /** Clasificación por la FORMA de la URL (los dominios rotan cada pocos días). */
    static String tipoDe(String url) {
        if (url == null) return "otra";
        String l = url.trim().toLowerCase(Locale.ROOT);
        // Los marcadores del proveedor empiezan por .LS. (con o sin http://), y los
        // de redirección secundaria por .LS.V2redirectV2…: todos van al glbr.
        if (l.startsWith(".ls.") || l.startsWith("ls.")
                || l.startsWith("http://.ls.") || l.startsWith("http://ls.")) {
            return "marcador";
        }
        if (l.contains("ordernap") || l.contains("quotarevival") || l.contains("/e/")) return "embed";
        if (l.endsWith(".m3u8") || l.contains(".m3u8?") || l.endsWith(".mpd") || l.contains(".mpd?")) {
            return "directa";
        }
        if (l.endsWith(".html") || l.endsWith("/")) return "pagina";
        return "otra";
    }

    /** Parsea un objeto JSON que puede traer sufijo ({@code …} -- double_redirect). */
    private static JsonObject primerObjeto(String crudo) {
        try {
            JsonElement e = JsonParser.parseString(crudo);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception ignored) { }
        int inicio = crudo.indexOf('{');
        if (inicio < 0) return null;
        int profundidad = 0;
        boolean enCadena = false, escapado = false;
        for (int i = inicio; i < crudo.length(); i++) {
            char c = crudo.charAt(i);
            if (enCadena) {
                if (escapado) escapado = false;
                else if (c == '\\') escapado = true;
                else if (c == '"') enCadena = false;
                continue;
            }
            if (c == '"') enCadena = true;
            else if (c == '{') profundidad++;
            else if (c == '}') {
                profundidad--;
                if (profundidad == 0) {
                    try {
                        JsonElement e = JsonParser.parseString(crudo.substring(inicio, i + 1));
                        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
                    } catch (Exception ex) { return null; }
                }
            }
        }
        return null;
    }

    /** Cabeceras del proveedor, normalizadas a String. */
    static Map<String, String> cabecerasDe(JsonObject o) {
        Map<String, String> out = new LinkedHashMap<>();
        if (o == null) return out;
        JsonElement h = o.get("headers");
        if (h != null && h.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : h.getAsJsonObject().entrySet()) {
                if (e.getValue() != null && !e.getValue().isJsonNull()) {
                    out.put(e.getKey(), e.getValue().getAsString());
                }
            }
        }
        String ag = texto(o, "agent");
        if (!out.containsKey("User-Agent") && ag != null && DramaResolucion.pareceUnUa(ag)) {
            out.put("User-Agent", ag);
        }
        return out;
    }

    // ─────────────────────────── resolución (red) ───────────────────────────

    /** El Redirector: marcador {@code .LS.} → JSON con url, agente y cabeceras. */
    private static JsonObject glbr(String fg, String idLive, Cruda c) throws Exception {
        JsonObject extra = new JsonObject();
        extra.addProperty("id", idLive);
        extra.addProperty("url", c.url);
        extra.addProperty("agent", c.agente == null || c.agente.isEmpty() ? "redirect" : c.agente);
        JsonObject r = post(API_REDIRECT, fg, extra);
        JsonObject data = r.getAsJsonObject("data");
        String du = data == null ? "" : texto(data, "url");
        if (du.isEmpty()) throw new IOException("el marcador no resuelve");
        JsonElement e;
        try { e = JsonParser.parseString(du); } catch (Exception ex) { e = null; }
        if (e != null && e.isJsonObject()) return e.getAsJsonObject();
        JsonObject simple = new JsonObject();
        simple.addProperty("url", du);
        return simple;
    }

    /** Resuelve TODAS las opciones del canal y las ordena: las que emiten, primero. */
    static List<Fila> resolver(String codigo, String idLive) throws Exception {
        String fg = codigo == null || codigo.trim().isEmpty() ? CODIGO_POR_DEFECTO : codigo.trim();
        JsonObject extra = new JsonObject();
        extra.addProperty("id", idLive);
        JsonObject r = post(API_BASE + "glasbi", fg, extra);
        JsonElement live = r.get("live");
        if (live == null || !live.isJsonObject() || live.getAsJsonObject().size() == 0) {
            return Collections.emptyList();
        }
        List<Cruda> crudas = new ArrayList<>();
        Set<String> vistos = new LinkedHashSet<>();
        for (Cruda c : trocear(live.getAsJsonObject())) {
            if (c.url.isEmpty() || !vistos.add(c.url)) continue;
            crudas.add(c);
        }
        if (crudas.isEmpty()) return Collections.emptyList();

        // El worker iba en serie porque Python Workers no tienen hilos. Aquí sí:
        // 4 sondas a la vez bajan beIN de ~16 s a ~4 s (medido en el móvil).
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, crudas.size()));
        List<Future<Fila>> futuros = new ArrayList<>();
        for (int i = 0; i < crudas.size(); i++) {
            final int n = i;
            final Cruda c = crudas.get(i);
            futuros.add(pool.submit(new Callable<Fila>() {
                @Override public Fila call() { return resolverUna(fg, idLive, n, c); }
            }));
        }
        List<Fila> filas = new ArrayList<>();
        for (Future<Fila> f : futuros) {
            try {
                Fila fila = f.get();
                if (fila != null) filas.add(fila);
            } catch (Exception ignored) { }
        }
        pool.shutdownNow();

        // Dos marcadores distintos pueden acabar en la misma URL: se queda el más rápido.
        Map<String, Fila> unicas = new LinkedHashMap<>();
        for (Fila f : filas) {
            String clave = f.url.isEmpty() ? "origen:" + f.origen : f.url;
            Fila anterior = unicas.get(clave);
            if (anterior == null || f.ms < anterior.ms) unicas.put(clave, f);
        }
        List<Fila> salida = new ArrayList<>(unicas.values());
        Collections.sort(salida, new Comparator<Fila>() {
            @Override public int compare(Fila a, Fila b) {
                if (a.emite != b.emite) return a.emite ? -1 : 1;
                return Long.compare(a.ms, b.ms);
            }
        });
        return salida;
    }

    /** Una opción: glbr si hace falta, sonda con sus cabeceras, y medida de tiempo. */
    private static Fila resolverUna(String fg, String idLive, int n, Cruda c) {
        Fila f = new Fila(n, c.url, c.tipo);
        long t0 = System.currentTimeMillis();
        try {
            String destino = c.url;
            if ("marcador".equals(c.tipo)) {
                JsonObject info = glbr(fg, idLive, c);
                destino = texto(info, "url").trim();
                if (!esHttp(destino)) throw new IOException("el marcador no dio URL válida");
                f.cabeceras.putAll(cabecerasDe(info));
                f.ua = texto(info, "agent");
                f.mediatype = texto(info, "mediatype");
                JsonElement sw = info.get("swap");
                if (sw != null && sw.isJsonObject()) f.swap = sw.getAsJsonObject();
                f.tipo = "directa";   // ya no es un marcador: es un index.html con #EXTM3U
            } else {
                f.cabeceras.putAll(c.cabeceras);
                f.ua = c.agente;
            }
            f.url = destino;
            if (!f.cabeceras.containsKey("Referer")) {
                String referer = origenDe(destino);
                if (referer != null) f.cabeceras.put("Referer", referer);
            }
            f.referer = f.cabeceras.get("Referer");
            String uaCabecera = f.cabeceras.get("User-Agent");
            if (uaCabecera != null && !uaCabecera.isEmpty()) f.ua = uaCabecera;

            Prueba p = probar(destino, f.cabeceras);
            f.http = p.status;
            f.hls = p.hls;
            f.content_type = p.contentType == null ? "" : p.contentType;
            f.emite = p.ok;
            f.error = p.error == null ? "" : p.error;
        } catch (Exception e) {
            f.error = recorte(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        f.ms = System.currentTimeMillis() - t0;
        return f;
    }

    /** Comprobación real con las cabeceras que el proveedor mandó para ESTA opción. */
    private static Prueba probar(String url, Map<String, String> cabeceras) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("GET");
            // v7.39.15-fix — sonda en paralelo: 8 s de tope basta para #EXTM3U y
            // evita que la carrera se quede sin opciones mientras tanto.
            con.setConnectTimeout(4000);
            con.setReadTimeout(8000);
            con.setInstanceFollowRedirects(true);
            con.setRequestProperty("User-Agent", UA);
            if (cabeceras != null) {
                for (Map.Entry<String, String> e : cabeceras.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        con.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            int st = con.getResponseCode();
            String tipo = con.getContentType();
            InputStream is = st >= 400 ? con.getErrorStream() : con.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream(4096);
            byte[] tmp = new byte[4096];
            int leido, total = 0;
            while (is != null && total < TOPE_LECTURA && (leido = is.read(tmp)) > 0) {
                bo.write(tmp, 0, leido);
                total += leido;
                if (bo.toString("UTF-8").contains("#EXTM3U")) break;
            }
            String texto = bo.toString("UTF-8");
            boolean hls = texto.contains("#EXTM3U");
            String ct = tipo == null ? "" : tipo.toLowerCase(Locale.ROOT);
            boolean medio = ct.startsWith("audio/") || ct.startsWith("video/")
                    || ct.startsWith("application/vnd.apple.mpegurl")
                    || ct.startsWith("application/x-mpegurl")
                    || ct.startsWith("application/octet-stream");
            boolean ok = st == 200 && (hls || (medio && total > 0));
            return new Prueba(ok, st, hls, tipo == null ? "" : tipo,
                    ok ? "" : (st == 200 ? "sin vídeo" : "HTTP " + st));
        } catch (Exception e) {
            return new Prueba(false, 0, false, "",
                    recorte(e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            if (con != null) con.disconnect();
        }
    }

    // ─────────────────────────── API para PlayerActivity ───────────────────────────

    /**
     * Resuelve el canal entrando en la app. Nunca lanza: si el proveedor falla se
     * devuelve una lista vacía y el plan B de siempre sigue funcionando.
     */
    static List<DramaResolucion.Opcion> opciones(String codigo, String idLive) {
        if (idLive == null || idLive.isEmpty()) return Collections.emptyList();
        Cache c = CACHE.get(idLive);
        if (c != null && System.currentTimeMillis() - c.cuando < VIGENCIA_MS) {
            ultimoOrigen = c.desdeDisco ? "disco" : "memoria";
            return aOpciones(c.filas);
        }
        // v7.39.15-speed — el disco primero: 0 ms frente a los 6-13 s de la red.
        List<Fila> guardadas = leerDisco(idLive);
        if (!guardadas.isEmpty()) {
            ultimoOrigen = "disco";
            synchronized (CACHE) {
                CACHE.put(idLive, new Cache(System.currentTimeMillis(), guardadas, true));
            }
            return aOpciones(guardadas);
        }
        ultimoOrigen = "red";
        try {
            List<Fila> filas = resolver(codigo, idLive);
            if (filas.isEmpty()) return Collections.emptyList();
            synchronized (CACHE) {
                CACHE.put(idLive, new Cache(System.currentTimeMillis(), filas, false));
                if (CACHE.size() > 24) CACHE.remove(CACHE.keySet().iterator().next());
            }
            escribirDisco(idLive, filas);
            return aOpciones(filas);
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** Las opciones que ya resolvimos (memoria o disco), para arrancar sin esperar. */
    static List<DramaResolucion.Opcion> enCache(String idLive) {
        if (idLive == null) return Collections.emptyList();
        Cache c = CACHE.get(idLive);
        if (c != null && System.currentTimeMillis() - c.cuando < VIGENCIA_MS) {
            ultimoOrigen = c.desdeDisco ? "disco" : "memoria";
            return aOpciones(c.filas);
        }
        List<Fila> guardadas = leerDisco(idLive);
        if (!guardadas.isEmpty()) {
            ultimoOrigen = "disco";
            synchronized (CACHE) {
                CACHE.put(idLive, new Cache(System.currentTimeMillis(), guardadas, true));
            }
            return aOpciones(guardadas);
        }
        return Collections.emptyList();
    }

    private static List<Fila> leerDisco(String idLive) {
        if (PREFS == null || idLive == null) return Collections.emptyList();
        try {
            long cuando = PREFS.getLong("t_" + idLive, 0L);
            if (cuando <= 0 || System.currentTimeMillis() - cuando >= VIGENCIA_DISCO_MS)
                return Collections.emptyList();
            String json = PREFS.getString("f_" + idLive, null);
            if (json == null || json.length() < 10) return Collections.emptyList();
            Fila[] array = GSON.fromJson(json, Fila[].class);
            if (array == null) return Collections.emptyList();
            List<Fila> out = new ArrayList<>();
            for (Fila f : array) {
                if (f != null && f.url != null && !f.url.isEmpty()) out.add(f);
            }
            return out;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    private static void escribirDisco(String idLive, List<Fila> filas) {
        if (PREFS == null || filas == null || filas.isEmpty()) return;
        try {
            String json = GSON.toJson(filas);
            if (json == null || json.length() > 60000) return;
            PREFS.edit()
                    .putString("f_" + idLive, json)
                    .putLong("t_" + idLive, System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) { }
    }

    static long cacheEdadSegundos(String idLive) {
        Cache c = idLive == null ? null : CACHE.get(idLive);
        return c == null ? 0 : (System.currentTimeMillis() - c.cuando) / 1000L;
    }

    /** Paso final (puro): filas medidas → opciones del plan B, con UA y Referer. */
    static List<DramaResolucion.Opcion> aOpciones(List<Fila> filas) {
        List<DramaResolucion.Opcion> out = new ArrayList<>();
        if (filas == null) return out;
        for (Fila f : filas) {
            if (f == null || !urlValida(f.url)) continue;
            if (DramaResolucion.esPaginaDePortal(f.url)) continue;
            DramaResolucion.Tipo t = DramaResolucion.Tipo.DIRECTA;
            String tipo = f.tipo == null ? "" : f.tipo.toLowerCase(Locale.ROOT);
            if ("embed".equals(tipo)) t = DramaResolucion.Tipo.EMBEBIDA;
            else if ("pagina".equals(tipo) || "otra".equals(tipo)) {
                t = (f.hls || DramaResolucion.esPlaylist(f.url)
                        || DramaResolucion.esHostDeLaCadena(f.url))
                        ? DramaResolucion.Tipo.DIRECTA : DramaResolucion.Tipo.PAGINA;
            }
            String ua = (f.ua != null && DramaResolucion.pareceUnUa(f.ua)) ? f.ua : null;
            String referer = (f.referer == null || f.referer.isEmpty()) ? null : f.referer;
            out.add(DramaResolucion.deApi(f.url, t, ua, referer, f.n, f.http, f.emite));
        }
        return out;
    }

    // ─────────────────────────── utilidades ───────────────────────────

    private static byte[] leer(InputStream is, int tope) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(8192);
        if (is == null) return bo.toByteArray();
        byte[] tmp = new byte[8192];
        int n, total = 0;
        while ((n = is.read(tmp)) > 0) {
            bo.write(tmp, 0, n);
            total += n;
            if (total > tope) break;
        }
        is.close();
        return bo.toByteArray();
    }

    /** Acepta http(s) y los marcadores {@code .LS.} pendientes de resolver. */
    private static boolean urlValida(String u) {
        if (u == null) return false;
        String l = u.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty() || l.contains("varshow_stats") || l.contains("function(")) return false;
        if (l.startsWith("http://") || l.startsWith("https://")) return true;
        return l.startsWith(".ls.") || l.startsWith("ls.");
    }

    /** Lo que devuelve el glbr ya tiene que ser una URL absoluta. */
    private static boolean esHttp(String u) {
        if (u == null) return false;
        String l = u.trim().toLowerCase(Locale.ROOT);
        return (l.startsWith("http://") || l.startsWith("https://")) && !l.contains("varshow_stats");
    }

    /** Origin de una URL, para usar como Referer cuando el proveedor no lo mandó. */
    private static String origenDe(String url) {
        try {
            URL u = new URL(url);
            int p = u.getPort();
            return u.getProtocol() + "://" + u.getHost() + (p > 0 ? ":" + p : "") + "/";
        } catch (Exception e) {
            return null;
        }
    }

    private static String texto(JsonObject o, String k) {
        if (o == null) return "";
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) return "";
        try { return e.getAsString(); } catch (Exception ex) { return ""; }
    }

    private static int entero(JsonObject o, String k, int def) {
        if (o == null) return def;
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) return def;
        try { return e.getAsInt(); } catch (Exception ex) { return def; }
    }

    private static String recorte(String s) {
        if (s == null) return "";
        String l = s.replaceAll("\\s+", " ").trim();
        return l.length() > 160 ? l.substring(0, 160) : l;
    }
}
