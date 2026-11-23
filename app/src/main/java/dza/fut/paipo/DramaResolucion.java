package dza.fut.paipo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * v7.38.0 — TODOS los servidores de un canal de Drama, sin perder ninguno.
 *
 * <p><b>Lo que estaba mal (medido 2026-11-17 contra el servidor real).</b> El
 * campo {@code backup} de glasbi es una lista separada por {@code " -;- "} en la
 * que cada entrada es UNA de estas tres cosas:
 *
 * <pre>
 *   http://.LS.V2live_tv_custom_handler_…_SD_/s        -- redirect
 *   {"url":"https://ordernap.net/e/…","agent":"Mozilla…","iframe":"…",
 *    "headers":{"Referer":"…"},"description":"DLW"}  -- double_redirect
 *   http://primetv.cc.cd/beinfhd11/…/mono.tbin.m3u8    -- Mozilla
 * </pre>
 *
 * La app se quedaba con la PRIMERA «no marcador» y tiraba el resto. En beIN eso
 * significaba quedarse justo con la directa que da 403 y perder las embebidas
 * que sí emiten (ocho servidores reducidos a uno). Además se ignoraba el
 * {@code agent}/{@code headers} que el propio proveedor manda para cada opción:
 * sin ellos el CDN contesta 403.
 *
 * <p>Esta clase solo ordena y clasifica: no abre red. Se prueba en JVM.
 */
public final class DramaResolucion {

    /** De qué clase es cada servidor. */
    public enum Tipo {
        /** Marcador {@code .LS.V2…}: solo lo resuelve el glbr del sitio, que hoy da 404. */
        MARCADOR,
        /** Página de embed (iframe con su propio reproductor). Es la que emite. */
        EMBEBIDA,
        /** Playlist/stream directo (m3u8, mp4…). */
        DIRECTA,
        /** Página normal (YouTube, un portal…): se puede abrir, pero no es un stream. */
        PAGINA
    }

    /** Un servidor del canal, con TODO lo que el proveedor manda para él. */
    public static final class Opcion {
        public final String url;
        public final Tipo tipo;
        public final String ua;         // User-Agent que exige ESTE servidor
        public final String referer;    // Referer/Origin que exige ESTE servidor
        public final String descripcion;
        public final boolean iframe;    // el proveedor pide meterlo en un iframe
        /** v7.38.1 — «KID:CLAVE» en hexadecimal si el canal va cifrado en ClearKey. */
        public final String clearKey;
        /** v7.39.11 — lo que la API respondió por esta opción: 0 = no se comprobó. */
        public final int http;
        /** v7.39.11 — lo que la API dice que emite. {@code null} = no lo dijo. */
        public final Boolean emite;

        Opcion(String url, Tipo tipo, String ua, String referer,
               String descripcion, boolean iframe) {
            this(url, tipo, ua, referer, descripcion, iframe, null, 0, null);
        }

        Opcion(String url, Tipo tipo, String ua, String referer,
               String descripcion, boolean iframe, String clearKey) {
            this(url, tipo, ua, referer, descripcion, iframe, clearKey, 0, null);
        }

        Opcion(String url, Tipo tipo, String ua, String referer, String descripcion,
               boolean iframe, String clearKey, int http, Boolean emite) {
            this.url = url;
            this.tipo = tipo;
            this.ua = ua;
            this.referer = referer;
            this.descripcion = descripcion == null ? "" : descripcion;
            this.iframe = iframe;
            this.http = http;
            this.emite = emite;
            this.clearKey = clearKey;
        }

        /** Texto de una línea para el log y para el chip de servidores. */
        public String etiqueta() {
            String d = descripcion.isEmpty() ? "" : (" " + descripcion);
            return tipo + d + " → " + url;
        }

        @Override public String toString() { return etiqueta(); }
    }

    private DramaResolucion() { }

    /**
     * v7.38.7 — una url que YA se vio reproducir en este canal, con las cabeceras
     * exactas con las que el CDN la aceptó. Se clasifica por su forma: un m3u8 es
     * DIRECTA y se abre en ExoPlayer. Si algún día llega algo que no es un stream,
     * se marca PAGINA y el plan B no lo tratará como vídeo.
     */
    /**
     * v7.38.8 — una opción que trae la API de la cadena: ya viene probada (la API dice
     * si emite) y con su número de opción, que es el que usa su proxy de playlist.
     */
    @NonNull
    static Opcion deApi(@NonNull String url, @NonNull Tipo tipo, @Nullable String ua,
                        @Nullable String referer, int n) {
        return deApi(url, tipo, ua, referer, n, 0, null);
    }

    /** v7.39.11 — con lo que la API comprobó de esa opción (http, emite). */
    @NonNull
    static Opcion deApi(@NonNull String url, @NonNull Tipo tipo, @Nullable String ua,
                        @Nullable String referer, int n, int http, @Nullable Boolean emite) {
        String desc = (tipo == Tipo.DIRECTA ? "api·directa" : "api·" + tipo.name().toLowerCase(Locale.ROOT))
                + " [" + n + "]";
        return new Opcion(url, tipo, ua, referer, desc, tipo == Tipo.EMBEBIDA, null, http, emite);
    }

    @NonNull
    static Opcion directaCon(@NonNull String url, @Nullable String ua, @Nullable String referer) {
        Tipo t = clasificar(url, false);
        if (t != Tipo.DIRECTA) t = Tipo.PAGINA;
        String n = t == Tipo.DIRECTA ? "recordado" : "recordado (no es stream)";
        Opcion o = new Opcion(url, t, ua, referer, n, false);
        return o;
    }

    /**
     * v7.38.7 — <b>fusiona lo que la app RECUERDA de este canal con lo que acaba de
     * entregar Drama.</b> Los recordados van primero: ya se comprobó que emiten.
     *
     * <p>Se deduplica por url: si Drama vuelve a entregar la misma url, no se repite.
     * Y una url recordada nunca se degrada — se conserva su UA y su Referer, que son
     * los que el CDN exige (con otro UA contesta 403; medido con primetv).</p>
     *
     * @param recordados los que la app ya vio funcionar en este canal ({@code ServidoresDelCanal})
     * @param utiles     los que Drama acaba de entregar ({@link #utiles})
     */
    @NonNull
    static List<Opcion> conRecordados(@Nullable List<Opcion> recordados,
                                      @Nullable List<Opcion> utiles) {
        List<Opcion> out = new ArrayList<>();
        LinkedHashSet<String> vistos = new LinkedHashSet<>();

        // 1) lo recordado, en el orden en que la propia memoria lo puso (fiables primero)
        if (recordados != null) {
            for (Opcion o : recordados) {
                if (o == null || o.url == null) continue;
                if (o.tipo == Tipo.MARCADOR) continue;
                if (!vistos.add(clave(o.url))) continue;
                out.add(o);
            }
        }

        // 2) lo que Drama entrega ahora, saltando lo que ya está recordado (así NO se
        //    pierden el UA ni el Referer con los que el CDN ya aceptó esa url)
        List<Opcion> nuevas = new ArrayList<>();
        if (utiles != null) {
            for (Opcion o : utiles) {
                if (o == null || o.url == null) continue;
                if (!vistos.add(clave(o.url))) continue;
                nuevas.add(o);
            }
        }
        // el orden conocido de Drama (embebidas antes que directas) se conserva en la cola
        out.addAll(ordenarSinRepetir(nuevas));
        return out;
    }

    /**
     * v7.38.10 — ¿es un host de la cadena de Drama? (los que publican el manifiesto
     * dentro de un {@code index.html}).
     *
     * <p>Medido el 2026-11-18: la cadena rota los dominios cada pocos días
     * ({@code superdatanet}, {@code maxcontenthub}, {@code maxwordsandroidios},
     * {@code datahostingapiportal}, {@code rapidbackend}, {@code buildapiplatform},
     * {@code ultraiossoftstarsfeedmoon}…). Una lista cerrada caducaría, así que se
     * reconoce por la FORMA de la url, que sí se mantiene: {@code /hd/…}, {@code /fk/…},
     * {@code /sd/…}, {@code /pages/…}, {@code /mirsp/…} — y siempre un
     * {@code index.html} al final.</p>
     */
    public static boolean esHostDeLaCadena(@Nullable String u) {
        if (u == null) return false;
        String l = u.toLowerCase(Locale.ROOT);
        // v7.38.10 — el sitio de Drama SÍ es la cadena, pero la API NO: su
        // `/p/…`/`/ps/…` es un proxy, no un `index.html`. Antes `contains("dramalive")`
        // a secas marcaba el proxy como host de la cadena y lo mandaba a ExoPlayer por
        // el camino equivocado. Los proxies se reconocen porque traen `/p/` o `/ps/`
        // justo después del host.
        if (l.contains("dramalive")) return !l.matches("^https?://[^/]+/(p|ps)/.*");
        boolean formaDeLaCadena = l.contains("/hd/") || l.contains("/fk/")
                || l.contains("/sd/") || l.contains("/pages/") || l.contains("/mirsp/");
        return formaDeLaCadena && l.contains("index.html");
    }

    /**
     * v7.38.9 — <b>¿esta opción no es vídeo, sino una página web disfrazada de canal?</b>
     *
     * <p>Medido con la API el 2026-11-18: {@code live_tv_beinsportnews} trae como opción
     * {@code https://www.youtube.com/@beINSPORTS/live} (tipo {@code otra}, http 200). La
     * API la marca {@code emite:false}, pero por el filtro de contenido de la v7.38.9
     * entraba igual y podía gastar un turno entero del plan B cargando un YouTube en el
     * marco. Lo mismo con {@code shoof.alkass.net/live?ch=two}: es un portal, no un
     * manifiesto.</p>
     *
     * <p>Ojo con el equilibrio: un {@code index.html} de los hosts de la cadena SÍ sirve
     * (ahí vive el manifiesto), así que una página normal NO se descarta. Solo se
     * descartan los portales de vídeo que nunca entregan el stream a un WebView sin
     * sesión: YouTube, Vimeo, Dailymotion, Twitch y Facebook.</p>
     */
    public static boolean esPaginaDePortal(@Nullable String u) {
        if (u == null) return false;
        String l = u.toLowerCase(Locale.ROOT);
        // v7.38.10 — un host de la cadena SÍ se abre (ahí vive el manifiesto), así que
        // nunca cuenta como portal aunque la url traiga cosas raras.
        if (esHostDeLaCadena(l)) return false;
        return l.contains("youtube.com") || l.contains("youtu.be")
                || l.contains("vimeo.com") || l.contains("dailymotion.com")
                || l.contains("twitch.tv") || l.contains("facebook.com/watch")
                // portales árabes que traen como «opción» una web con su propio reproductor
                || l.contains("shoof.") || l.contains("alkass.net/live")
                || l.contains("aflam4you") || l.contains("dlive.sx/cast");
    }

    /**
     * v7.38.10 — ¿hay que abrir esta página en el WebView (capturar el manifiesto) en vez
     * de mandarla a ExoPlayer?
     *
     * <p><b>El fallo que arregla.</b> Medido con {@code live_tv_beinsport1max}: la opción
     * que la API confirma como emisora (la única sana) es
     * {@code max10.maxwordsandroidios.shop/pages/…/index.html}. La app la metía en el
     * WebView… y la página se iba a su propio reproductor, que no da el manifiesto sin
     * sesión. Mientras tanto, las otra cinco opciones son Widevine o 403: el canal se
     * queda en negro aunque quede «un servidor bueno», que es justo lo que el usuario ve.</p>
     *
     * <p>A un host de la cadena el manifiesto se le pide <b>directamente</b> (su
     * {@code index.html} responde {@code #EXTM3U}, medido).</p>
     */
    public static boolean abreEnExoPlayerDirecto(@Nullable String u) {
        return esHostDeLaCadena(u);
    }

    /**
     * v7.38.8 — <b>el plan de ataque del canal, en el orden en que hay que probarlo.</b>
     *
     * <ol>
     *   <li><b>La memoria del canal</b> ({@code ServidoresDelCanal}): lo que en ESTE
     *       móvil ya se vio emitir, con su UA y su Referer exactos.</li>
     *   <li><b>Lo que la API probó que emite</b>, <em>en el orden de la API</em>. Ese
     *       orden es importante y por eso NO se reordena: dentro van primero las
     *       playlists proxadas ({@code /p/…}, DIRECTA, ExoPlayer nativo) y detrás la
     *       página original de cada una ({@code EMBEBIDA}, plan B).</li>
     *   <li><b>Lo que Drama acaba de entregar</b>, con el orden de siempre
     *       ({@link #ordenarSinRepetir}: embebidas antes que directas).</li>
     * </ol>
     *
     * <p>Ojo con el paso 2: {@link #conRecordados} manda las nuevas por
     * {@code ordenarSinRepetir}, que pone <em>todas</em> las EMBEBIDA antes que las
     * DIRECTA. Aplicado a las opciones de la API eso pondría la página lenta delante de
     * la playlist proxada rápida, que es exactamente al revés de lo que interesa. Por eso
     * este método existe en vez de reutilizar aquel.</p>
     */
    @NonNull
    static List<Opcion> planDeAtaque(@Nullable List<Opcion> recordados,
                                     @Nullable List<Opcion> deLaApi,
                                     @Nullable List<Opcion> utilesDeDrama) {
        List<Opcion> out = new ArrayList<>();
        LinkedHashSet<String> vistos = new LinkedHashSet<>();

        if (recordados != null) {
            for (Opcion o : recordados) {
                if (o == null || o.url == null) continue;
                if (o.tipo == Tipo.MARCADOR) continue;
                if (!vistos.add(clave(o.url))) continue;
                out.add(o);
            }
        }
        if (deLaApi != null) {
            for (Opcion o : deLaApi) {                    // orden de la API, SIN tocar
                if (o == null || o.url == null) continue;
                if (o.tipo == Tipo.MARCADOR) continue;
                if (!vistos.add(clave(o.url))) continue;
                if (esPaginaDePortal(o.url)) continue;    // v7.38.9: YouTube y compañía
                out.add(o);
            }
        }
        if (utilesDeDrama != null) {
            List<Opcion> cola = new ArrayList<>();
            for (Opcion o : utilesDeDrama) {
                if (o == null || o.url == null) continue;
                if (!vistos.add(clave(o.url))) continue;
                if (esPaginaDePortal(o.url)) continue;
                cola.add(o);
            }
            out.addAll(ordenarSinRepetir(cola));
        }
        return out;
    }

    /**
     * v7.39.7 — <b>la lista que ve el usuario, sin los portales.</b>
     *
     * <p>El logcat del usuario (2026-11-19 14:51:10) enseñaba en la fila de servidores
     * de beIN Sports:</p>
     *
     * <pre>
     *   · EMBEBIDA → https://www.youtube.com/@beINSPORTS/live
     * </pre>
     *
     * <p>Ese YouTube no emite nada dentro de un WebView sin sesión y, cuando le tocaba
     * el turno, se quedaba 30 s con el marco cargado («15 s sin vídeo; se le dan 15 s
     * más»). {@link #esPaginaDePortal} ya existía, pero solo se aplicaba en
     * {@code planDeAtaque}: {@code opciones()} y {@code utiles()} no lo llamaban.</p>
     *
     * <p>Se filtra por <b>forma de la URL</b>, no por etiqueta: una opción puede venir
     * marcada como EMBEBIDA y ser un portal, o al revés.</p>
     */
    @NonNull
    public static List<Opcion> sinPortales(@NonNull List<Opcion> opciones) {
        List<Opcion> out = new ArrayList<>();
        for (Opcion o : opciones) {
            if (o == null || o.url == null) continue;
            if (esPaginaDePortal(o.url)) continue;
            out.add(o);
        }
        return out;
    }

    /**
     * Todos los servidores del canal, en orden de utilidad y sin repetir.
     *
     * @param url     {@code live.url} (suele ser un marcador)
     * @param backup  {@code live.backup} en crudo
     */
    public static List<Opcion> opciones(@Nullable String url, @Nullable String backup) {
        // v7.39.7 — los servidores son los servidores: aquí NO se descarta nada salvo
        // lo que no es un servidor (los marcadores .LS. son órdenes para el redirector
        // y el plan B los usa). El filtro de portales va en `sinPortales()`, que es lo
        // que ve el usuario.
        List<Opcion> todas = new ArrayList<>();
        if (url != null && !url.trim().isEmpty()) todas.add(deTexto(url.trim(), null, null));
        // v7.38.4: el troceado del backup vive en un solo sitio (DramaSesion), para
        // que el chip de calidad y el plan B no vean listas distintas del mismo canal.
        for (String trozo : DramaSesion.trozosDeBackup(backup)) {
            Opcion o = deTrozo(trozo);
            if (o != null) todas.add(o);
        }
        return ordenarSinRepetir(todas);
    }

    /** Las que merecen un intento de verdad (nada de marcadores). */
    public static List<Opcion> utiles(@Nullable String url, @Nullable String backup) {
        List<Opcion> out = new ArrayList<>();
        for (Opcion o : opciones(url, backup)) {
            if (o.tipo == Tipo.MARCADOR) continue;
            if (esEmbedMuerto(o.url)) continue;
            if (esMarcadorSinClasificar(o.url)) continue;   // v7.39.2
            if (esPaginaDePortal(o.url)) continue;          // v7.39.7: YouTube y compañía
            out.add(o);
        }
        return out;
    }

    /**
     * v7.39.2 — <b>una «url» que no es una url: es una orden para el redirector.</b>
     *
     * <p>Medido en el logcat del usuario (2026-11-18 13:49:21, beIN 1): el backup trae
     * entradas como</p>
     *
     * <pre>
     *   http://.LS.V2live_tv_custom_handler_live_tv_beinsport1_description_SD_/s
     *   http://.LS.V2LOAD_BALANCERlive_tv_beinsport1/s
     *   http://.LS.V2daddy_91/s
     * </pre>
     *
     * <p>No tienen host (empiezan por punto), así que no pueden resolver: los cuatro
     * murieron con {@code UnknownHostException} en 1 ms. Algunas llegaban clasificadas como
     * {@code PAGINA}/{@code EMBEBIDA} en vez de {@code MARCADOR}, y así se colaban hasta el
     * plan B: la app acabó abriendo {@code http://.LS.V2daddy_91/s} en el WebView ENCIMA del
     * vídeo que ya estaba sonando. Esta guarda cierra el paso por forma, no por etiqueta.</p>
     */
    public static boolean esMarcadorSinClasificar(@Nullable String u) {
        if (u == null || u.isEmpty()) return false;
        if (u.contains(".LS.") || u.contains("/.ls")) return true;
        // el patrón exacto: esquema://.LS.… o esquema://.algo — un host que empieza por punto
        return u.matches("^https?://\\.[^/]*$") || u.matches("^https?://\\.[^/]*/.*$");
    }

    /** Todas las embebidas, incluidas las que hoy sabemos muertas (para el log). */
    public static List<Opcion> embebidas(@Nullable String url, @Nullable String backup) {
        List<Opcion> out = new ArrayList<>();
        for (Opcion o : opciones(url, backup)) if (o.tipo == Tipo.EMBEBIDA) out.add(o);
        return out;
    }

    /** La primera embebida que queda (la que emite en los canales de beIN). */
    @Nullable public static Opcion mejorEmbebida(@Nullable String url, @Nullable String backup) {
        for (Opcion o : utiles(url, backup)) if (o.tipo == Tipo.EMBEBIDA) return o;
        return null;
    }

    /** La siguiente embebida después de {@code actual} (para no repetir al fallar). */
    @Nullable public static Opcion siguienteEmbebida(@Nullable String url, @Nullable String backup,
                                                     @Nullable String actual) {
        boolean pasado = (actual == null);
        for (Opcion o : utiles(url, backup)) {
            if (o.tipo != Tipo.EMBEBIDA) continue;
            if (actual != null && actual.equals(o.url)) { pasado = true; continue; }
            if (!pasado) continue;
            return o;
        }
        return null;
    }

    /**
     * v7.38.4 — EL SIGUIENTE SERVIDOR DE VERDAD: salta los ya probados y devuelve
     * el primero que quede, en el orden de {@link #utiles}.
     *
     * <p><b>Qué arregla.</b> Esta decisión vivía en {@code PlayerActivity} con un
     * {@code return null} dentro del bucle: al encontrarse un servidor ya probado
     * <em>abortaba la lista completa</em> en vez de saltarlo. Con la lista ordenada
     * por {@code utiles} — que pone las EMBEBIDAS primero — el canal se quedaba en
     * cero después de intentar <b>solo el primer</b> servidor, y el log decía «se
     * han probado TODOS los servidores» con siete/ocho sin abrir. Ese síntoma es
     * «pulso el canal y no reproduce».
     *
     * <p>Se trae aquí porque es aritmética pura y se prueba en JVM
     * ({@code PlanBTest}); una Activity de 4 000 líneas no es sitio para una regla
     * que decide si un canal se ve o no.
     *
     * @param utiles      los servidores del canal, ya ordenados ({@link #utiles})
     * @param yaProbados  urls que este reproductor ya intentó (no se repiten)
     * @param actual      url que está sonando ahora mismo (no se repite)
     * @param enCurso     la embebida que se está mostrando (no se repite)
     * @return el primero no descartado, o {@code null} si de verdad no queda ninguno
     */
    @Nullable
    public static Opcion siguiente(@Nullable List<Opcion> utiles,
                                   @Nullable java.util.Collection<String> yaProbados,
                                   @Nullable String actual,
                                   @Nullable String enCurso) {
        if (utiles == null || utiles.isEmpty()) return null;
        for (Opcion o : utiles) {
            if (o == null || o.url == null) continue;
            if (actual != null && actual.equals(o.url)) continue;
            if (enCurso != null && enCurso.equals(o.url)) continue;
            if (yaProbados != null && yaProbados.contains(o.url)) continue;   // saltar, NO abortar
            return o;
        }
        return null;
    }

    /** Embeds que hoy sabemos muertos. Medido 2026-11-17: quotarevival pinta
     *  «NOT ALLOWED · domain protected» y no pide ni un segmento. */
    public static boolean esEmbedMuerto(@Nullable String url) {
        if (url == null) return false;
        return url.toLowerCase(Locale.ROOT).contains("quotarevival.");
    }

    /** ¿Es este enlace una página de embed (no un stream)? Puro. */
    public static boolean esEmbebida(@Nullable String u) {
        if (u == null) return false;
        String l = u.toLowerCase(Locale.ROOT);
        if (l.contains("youtube.com") || l.contains("youtu.be")) return false;
        return l.contains("ordernap.") || l.contains("quotarevival.") || l.contains("/e/")
                || l.contains("/embed/") || l.contains("embed.") || l.contains("player.");
    }

    /** ¿Es un playlist/stream que ExoPlayer puede abrir? Puro. */
    public static boolean esPlaylist(@Nullable String u) {
        if (u == null) return false;
        String l = u.toLowerCase(Locale.ROOT);
        // v7.39.5 — UN .ts/.JPG NO ES UN STREAM DE ARRANQUE: es un segmento o un cartel.
        // Medido en el logcat (2026-11-18 16:42): un `.ts` de otro canal llegó a la ventana
        // como si fuera un embed («TS not aligned»), y de ahí al bucle de avisos. Aquí se
        // corta en el origen. Antes un `.ts` caía en «PAGINA» (por contener «tracks-v1»…)
        // y se mandaba al WebView.
        if (l.contains(".ts") || l.contains(".jpg") || l.contains(".jpeg")
                || l.contains(".png") || l.contains(".gif") || l.contains(".webp")
                || l.contains("/poster") || l.contains("/sprite")) return false;
        return l.contains(".m3u8") || l.contains(".mpd") || l.contains(".mp4")
                || l.contains(".m4v") || l.contains("/hls/") || l.contains("tracks-v1");
    }

    // ── parseo ───────────────────────────────────────────────────────────────

    /** Un trozo del backup: puede ser JSON (iframe) o «url -- agente -- tipo». */
    @Nullable
    static Opcion deTrozo(@Nullable String trozo) {
        if (trozo == null) return null;
        String t = trozo.trim();
        if (t.isEmpty()) return null;

        if (t.startsWith("{")) {
            // {"url":"…","agent":"…","iframe":"…","headers":{…},"description":"DLW"} -- double_redirect
            // OJO: el tipo viene DETRÁS del JSON («...} -- double_redirect»), así que hay
            // que cortar en la última llave antes de parsear. (Fallo real: al parsear el
            // trozo entero, el JSON no cerraba y se perdían las embebidas.)
            int fin = t.lastIndexOf('}');
            String json = (fin > 0) ? t.substring(0, fin + 1) : t;
            boolean pideIframe = t.substring(Math.max(0, fin)).contains("double_redirect");
            try {
                JsonElement e = JsonParser.parseString(json);
                if (!e.isJsonObject()) return null;
                JsonObject o = e.getAsJsonObject();
                String u = texto(o, "url");
                if (u == null || !u.startsWith("http")) return null;
                String ua = texto(o, "agent");
                String desc = texto(o, "description");
                String ref = null;
                JsonElement h = o.get("headers");
                if (h != null && h.isJsonObject()) {
                    JsonObject ho = h.getAsJsonObject();
                    ref = texto(ho, "Referer");
                    if (ref == null) ref = texto(ho, "Origin");
                    if (ua == null) ua = texto(ho, "User-Agent");
                }
                boolean enIframe = o.has("iframe") || pideIframe
                        || "double_redirect".equalsIgnoreCase(texto(o, "type"));
                return new Opcion(u, clasificar(u, enIframe), ua, ref, desc, enIframe,
                        claveClearKey(o));
            } catch (Exception ignore) {
                return null;
            }
        }

        // «url -- agente -- tipo»  (el tipo final, p.ej. «redirect», no se usa: manda la url)
        String[] partes = t.split("\\s*--\\s*");
        String url = partes.length > 0 ? partes[0].trim() : "";
        String ua = partes.length > 1 ? partes[1].trim() : null;
        // el segundo trozo a veces NO es un UA sino el tipo de agente («redirect»,
        // «double_redirect»…): eso no es un User-Agent y no debe mandarse.
        if (ua != null && !pareceUnUa(ua)) ua = null;
        if (url.isEmpty()) return null;
        return deTexto(url, ua, null);
    }

    /**
     * v7.38.1 — saca «KID:CLAVE» del bloque {@code drm} del proveedor. Puro.
     *
     * <p>Medido con Abu Dhabi Al Emarat: {@code "drm":{"uuid":"CLEARKEY_UUID",
     * "clearkey":"HLefmCmE7OkZMgMKS7f6qg:4uUPr6kjguc1vA6KofZ7IA"}}. Es base64url
     * sin relleno y corresponde a un KID y una clave de 16 bytes.
     */
    @Nullable
    static String claveClearKey(@Nullable JsonObject o) {
        if (o == null) return null;
        JsonElement d = o.get("drm");
        if (d == null || !d.isJsonObject()) return null;
        JsonObject drm = d.getAsJsonObject();
        String ck = texto(drm, "clearkey");
        if (ck == null) ck = texto(drm, "clear_key");
        if (ck == null) return null;
        String[] par = ck.split(":");
        if (par.length != 2) return null;
        String kid = b64aHex(par[0]);
        String key = b64aHex(par[1]);
        if (kid == null || key == null) return null;
        return kid + ":" + key;
    }

    /**
     * base64url (sin relleno, como lo manda el proveedor) → hexadecimal.
     * «HLefmCmE7OkZMgMKS7f6qg» → «1cb79f982984ece91932030a4bb7faaa». Puro.
     */
    @Nullable
    static String b64aHex(@Nullable String b64) {
        if (b64 == null) return null;
        // v7.38.1: decodificador propio, sin android.util.Base64. Ese método es un
        // stub en los tests de JUnit (devolvía null y todo el DRM se perdía en
        // silencio), y así el cálculo queda cubierto por tests de verdad.
        String t = b64.trim().replace('-', '+').replace('_', '/');
        while (t.length() % 4 != 0) t = t + "=";
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buffer = 0, bits = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '=') break;
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+') v = 62;
            else if (c == '/') v = 63;
            else if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue;
            else return null;                      // carácter imposible: se descarta
            buffer = (buffer << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
            }
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length == 0) return null;
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte x : bytes) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** ¿Esto es un User-Agent o el nombre del agente del sitio? Puro. */
    static boolean pareceUnUa(@Nullable String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty() || t.equalsIgnoreCase("Mozilla")) return false;
        String l = t.toLowerCase(Locale.ROOT);
        if (l.equals("redirect") || l.equals("double_redirect") || l.equals("advanced")
                || l.equals("web-player") || l.equals("all_streams_redirect")) return false;
        return l.contains("mozilla/") || (l.contains("applewebkit") || l.contains("safari")
                || l.contains("chrome") || l.contains("okhttp"));
    }

    private static Opcion deTexto(String url, String ua, String referer) {
        return deTexto(url, ua, referer, null, false);
    }

    private static Opcion deTexto(String url, String ua, String referer,
                                  String descripcion, boolean iframe) {
        return new Opcion(url, clasificar(url, iframe), ua, referer, descripcion, iframe);
    }

    /** Clasifica sin red. Puro. */
    public static Tipo clasificar(@Nullable String url, boolean iframe) {
        if (url == null || url.isEmpty()) return Tipo.MARCADOR;
        String u = url.trim();
        if (!u.startsWith("http")) {
            // ".LS.V2…" — sin esquema: es la CADENA del marcador, no una url. Solo el
            // redirector del sitio la convierte en algo abrible (y solo dentro de su
            // navegador). Esto sigue siendo MARCADOR.
            return Tipo.MARCADOR;
        }
        if (esPlaylist(u)) return Tipo.DIRECTA;
        if (iframe || esEmbebida(u)) return Tipo.EMBEBIDA;
        // v7.38.8 — OJO, ESTE ORDEN IMPORTA. Antes un ".LS." se marcaba MARCADOR
        // aunque estuviera DENTRO de una url https válida, y eso tiraba opciones que
        // sí emiten. Medido con la API de la cadena (2026-11-18, beIN 1): el marcador
        // ".LS.V2…description_SD_/s" resuelve a
        //   https://spe6.speedsuperai.cfd/pages/alkoaqoohqze/index.html
        // y esa página SÍ emite (http 200), mientras que las dos «útiles» que la app
        // probaba (primetv y ordernap) daban 403. Ahora una url https que lleve ".LS."
        // como parámetro o en el host se clasifica por lo que ES, no por la etiqueta.
        // Una url https que no es playlist ni embed conocido (pero que la API de la
        // cadena dice que emite) es una PÁGINA abrible en el marco: no es stream, así
        // que ExoPlayer no la toca. Ojo: aquí ya NO se devuelve MARCADOR por llevar
        // ".LS." — eso es lo que se comía las opciones buenas.
        return Tipo.PAGINA;
    }

    /**
     * Orden: primero lo que de verdad emite.
     * <ol>
     *   <li>EMBEBIDA (es la que tiene el canal; beIN 1,2,3,5,6,News,Max)</li>
     *   <li>DIRECTA (m3u8; puede ser el cartel ruso: se comprueba al abrir)</li>
     *   <li>PAGINA (YouTube y demás: último recurso visible)</li>
     *   <li>MARCADOR (hoy no resuelve: se deja al final, no se borra)</li>
     * </ol>
     * Se quitan repetidas conservando la primera aparición.
     */
    static List<Opcion> ordenarSinRepetir(List<Opcion> todas) {
        int[] peso = new int[]{2, 0, 1, 3};   // EMBEBIDA, DIRECTA, PAGINA, MARCADOR
        List<Opcion> orden = new ArrayList<>();
        LinkedHashSet<String> vistas = new LinkedHashSet<>();
        for (int p = 0; p < 4; p++) {
            for (Opcion o : todas) {
                if (peso[o.tipo.ordinal()] != p) continue;
                if (!vistas.add(clave(o.url))) continue;
                orden.add(o);
            }
        }
        return orden;
    }

    /** Clave para deduplicar: sin esquema, sin www, sin barra final. */
    static String clave(@Nullable String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase(Locale.ROOT);
        u = u.replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    @Nullable
    private static String texto(JsonObject o, String campo) {
        try {
            JsonElement e = o.get(campo);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return null;
            String s = e.getAsString();
            return (s == null || s.trim().isEmpty()) ? null : s.trim();
        } catch (Exception ignore) {
            return null;
        }
    }
}
