package dza.fut.paipo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parser and compatibility helpers for saved Drama option responses.
 *
 * <p>Desde la v7.39.15 la resolución normal la hace {@link ApiDramaLocal}, DENTRO de
 * la app: este parser y este proxy quedan como compatibilidad con configuraciones
 * antiguas. Sin una base guardada a mano no se consulta ningún servidor nuestro.</p>
 */
final class ApiDrama {

    private ApiDrama() {}

    private static final String TAG = "BLABONGO_DEBUG";

    /**
     * Tiempo máximo de la consulta.
     *
     * <p><b>Por qué 12 s y no 2,5 s.</b> La v7.38.8 usaba 2,5 s para no frenar el
     * arranque. Medido el 2026-11-18: {@code /opciones} de beIN 5 tarda 13,3 s en UNA
     * sola opción (timeout interno de la API contra {@code rap8.rapidbackend.shop}) y
     * beIN 2 otros 13,1 s. Con 2,5 s la consulta caducaba SIEMPRE en esos canales y el
     * plan B se quedaba sin las opciones buenas — el canal en negro.</p>
     *
     * <p>Ahora no frena nada porque ya no está en el camino crítico: se lanza en paralelo
     * (ver {@code PlayerActivity.pedirOpcionesEnSegundoPlano}). Como nadie la espera,
     * vale la pena dejar que llegue.</p>
     */
    static final int TIEMPO_MS = 12000;

    /**
     * Ya NO hay base por defecto. El worker de Cloudflare que se desplegó el 2026-11-21
     * funcionaba, pero tenía cuota diaria: cada segmento contaba como petición. La
     * v7.39.15 hace lo mismo en el móvil ({@link ApiDramaLocal}), así que por defecto
     * este cliente queda apagado. Sólo se usa si el usuario guardó una base a mano.
     *
     * <p>El host antiguo de Render sigue rechazado por {@link #esHostRender(String)}.</p>
     */
    static final String BASE_POR_DEFECTO = null;

    /**
     * Lo que la API dice de una opción del canal. {@code n} es el índice que usa esa
     * API para el proxy ({@code /p/{codigo}/{id}/{n}.m3u8}).
     */
    static final class OpcionApi {
        final int n;
        @NonNull final String tipo;          // marcador | directa | embed
        @NonNull final String origen;        // el trozo tal cual vino de Drama
        @NonNull final String url;           // a dónde apunta de verdad
        @Nullable final String ua;
        @Nullable final String referer;
        final boolean emite;
        final int http;

        OpcionApi(int n, @NonNull String tipo, @NonNull String origen, @NonNull String url,
                  @Nullable String ua, @Nullable String referer, boolean emite, int http) {
            this.n = n;
            this.tipo = tipo;
            this.origen = origen;
            this.url = url;
            this.ua = ua;
            this.referer = referer;
            this.emite = emite;
            this.http = http;
        }

        /** ¿Es una de las que la app puede reproducir de verdad? */
        boolean sirve() {
            if (!emite) return false;
            if (url.startsWith("http")) return true;
            return false;
        }

        /**
         * v7.38.9 — <b>¿la API se equivoca al decir que esta opción no emite?</b>
         *
         * <p>Medido el 2026-11-18: la API marca {@code emite:false} a canales que SÍ
         * emiten, porque solo sabe probar HLS. Dos casos reales:</p>
         *
         * <ul>
         *   <li>{@code live_tv_abudabyuae}: manifiesto MPEG-DASH con
         *       {@code http:200} y {@code content_type: application/dash+xml}, y la API
         *       lo da por muerto porque no es un {@code .m3u8}. Su propio proxy lo
         *       confirma: {@code /p/…} contesta «esa opción no es un manifiesto HLS (usa
         *       su URL directa)» y {@code /stream?n=0} sí redirige al {@code .mpd}.</li>
         *   <li>{@code live_tv_alkaas2}: {@code shoof.alkass.net} responde
         *       {@code http:200} con una página que reproduce de verdad.</li>
         * </ul>
         *
         * <p>Así que «no emite» solo se acepta cuando el fallo es de verdad: 403, 404,
         * timeout o un error explícito. Un 2xx con contenido, o un DASH/HLS que la API
         * no sabe leer, se conserva como plan B: es gratis probarlo, y tirar una url
         * buena es exactamente el fallo que dejaba canales en negro.</p>
         */
        boolean podriaEmitir() {
            if (sirve()) return true;
            if (url == null || !url.startsWith("http")) return false;
            // Solo un NO ROTUNDO del servidor descarta una opción.
            if (http == 403 || http == 404 || http == 410) return false;
            // Widevine no se abre sin licencia: no gasta turno.
            if (esDashCifrado()) return false;
            // v7.38.11 — LO IMPORTANTE: un timeout NO descarta.
            //
            // La v7.38.8–7.38.10 exigían 2xx, así que se comían las opciones con
            // http:null (la sonda de la API les dio timeout a los 10 s). Y esas son
            // justo las que el proxy SÍ resuelve. Medido hoy:
            //   beIN 5, n=0 → http:null, timeout 13,3 s → /p/…/0.m3u8 da #EXTM3U
            //   beIN 2, n=0 → http:null, timeout 13,1 s → /p/…/0.m3u8 da #EXTM3U
            // Es exactamente el fallo de «faltan canales»: la API decía «no sé» y yo
            // lo leía como «no».
            return true;
        }

        /**
         * v7.38.10 — ¿este DASH va cifrado (y por tanto no lo podemos abrir)?
         *
         * <p>Dos señales, las dos medidas: el nombre ({@code cenc}, {@code _enc},
         * {@code _drm}) y que sea un {@code .mpd} pasando por un CDN que sirve CENC
         * (starzplay/intigral/otte). Ninguno de estos canales publica ClearKey: sin
         * licencia Widevine no hay nada que hacer, y fingir lo contrario es lo que
         * gastaba turnos en la 7.38.9.</p>
         */
        boolean esDashCifrado() {
            if (url == null) return false;
            String l = url.toLowerCase(Locale.ROOT);
            if (!l.contains(".mpd")) return false;
            // v7.38.10 — dos señales más, medidas en los .mpd reales de esta API:
            //  · `intigral-ott.net/…/manifest.mpd` es CENC de starzplay igual que los
            //    demás (misma plataforma, sin "cenc" en la ruta).
            //  · HTTP 299 no es un estado que use un CDN para un manifiesto válido; en
            //    esta API aparece justo en ese .mpd cifrado.
            if (http == 299) return true;
            if (l.contains("starzplay") || l.contains("intigral")) return true;
            return l.contains("cenc") || l.contains("_enc") || l.contains("_drm")
                    || l.contains("/dash/enc/") || l.contains("dash_enc");
        }
    }

    /** Respuesta completa de {@code /opciones}. */
    static final class Opciones {
        @NonNull final String codigo;
        @NonNull final String idLive;
        @NonNull final List<OpcionApi> opciones;
        final int emitiendo;

        Opciones(@NonNull String codigo, @NonNull String idLive,
                 @NonNull List<OpcionApi> opciones, int emitiendo) {
            this.codigo = codigo;
            this.idLive = idLive;
            this.opciones = opciones;
            this.emitiendo = emitiendo;
        }

        /**
         * Las que emiten <b>y</b> las que la API descarta por error (ver
         * {@link OpcionApi#podriaEmitir()}), en el orden en que la API las pone.
         *
         * <p>Primero las confirmadas y después las dudosas: si la API acertó, el orden
         * bueno no cambia; si se equivocó, hay una segunda oportunidad en vez de un
         * canal en negro.</p>
         */
        @NonNull
        List<OpcionApi> queEmiten() {
            List<OpcionApi> confirmadas = new ArrayList<>();
            List<OpcionApi> dudosas = new ArrayList<>();
            for (OpcionApi o : opciones) {
                if (o.sirve()) confirmadas.add(o);
                else if (o.podriaEmitir()) dudosas.add(o);
            }
            List<OpcionApi> out = new ArrayList<>(confirmadas);
            out.addAll(dudosas);
            return out;
        }

        /**
         * v7.38.11 — <b>TODAS las opciones que se pueden probar, en el orden de la app de
         * referencia</b>: primero las que la API confirmó, después las demás por su
         * número. Sin descartar nada por {@code emite} (ver {@link #aOpciones}).
         */
        @NonNull
        List<OpcionApi> ordenParaProbar() {
            List<OpcionApi> confirmadas = new ArrayList<>();
            List<OpcionApi> resto = new ArrayList<>();
            for (OpcionApi o : opciones) {
                if (o.url == null || !o.url.startsWith("http")) continue;
                if (o.sirve()) confirmadas.add(o);
                else if (o.podriaEmitir()) resto.add(o);
            }
            java.util.Collections.sort(resto, new java.util.Comparator<OpcionApi>() {
                @Override public int compare(OpcionApi a, OpcionApi b) {
                    return Integer.compare(a.n, b.n);
                }
            });
            List<OpcionApi> out = new ArrayList<>(confirmadas);
            out.addAll(resto);
            return out;
        }

        /** Solo las confirmadas por la API. */
        @NonNull
        List<OpcionApi> confirmadas() {
            List<OpcionApi> out = new ArrayList<>();
            for (OpcionApi o : opciones) if (o.sirve()) out.add(o);
            return out;
        }
    }

    // ───────────────────────── parseo (puro y testeable) ─────────────────────────

    /**
     * Lee la respuesta de {@code /opciones/{codigo}/{id_live}}. Puro: no toca red.
     *
     * @return null si el JSON no tiene la forma esperada (una API caída, un portal
     *         cautivo o un cambio de esquema no deben romper nada)
     */
    @Nullable
    static Opciones leerOpciones(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JsonElement raiz = JsonParser.parseString(json);
            if (raiz == null || !raiz.isJsonObject()) return null;
            JsonObject jo = raiz.getAsJsonObject();

            String codigo = texto(jo, "codigo");
            String idLive = null;
            JsonElement canal = jo.get("canal");
            if (canal != null && canal.isJsonObject()) {
                idLive = texto(canal.getAsJsonObject(), "id_live");
            }
            if (idLive == null) return null;

            int emitiendo = entero(jo, "emitiendo", 0);
            JsonElement arr = jo.get("opciones");
            if (arr == null || !arr.isJsonArray()) return null;

            List<OpcionApi> lista = new ArrayList<>();
            JsonArray a = arr.getAsJsonArray();
            for (JsonElement e : a) {
                if (e == null || !e.isJsonObject()) continue;
                JsonObject o = e.getAsJsonObject();
                String url = texto(o, "url");
                if (url == null || url.isEmpty()) continue;
                String tipo = texto(o, "tipo");
                String origen = texto(o, "origen");
                String ua = texto(o, "agent");
                String ref = null;
                JsonElement hs = o.get("headers");
                if (hs != null && hs.isJsonObject()) {
                    JsonObject h = hs.getAsJsonObject();
                    ref = texto(h, "Referer");
                    if (ref == null) ref = texto(h, "Origin");
                    if (ua == null) ua = texto(h, "User-Agent");
                }
                lista.add(new OpcionApi(
                        entero(o, "n", -1),
                        tipo == null ? "" : tipo,
                        origen == null ? url : origen,
                        url, ua, ref,
                        booleano(o, "emite", false),
                        entero(o, "http", 0)));
            }
            return new Opciones(codigo == null ? "" : codigo, idLive, lista, emitiendo);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * v7.38.11 — <b>LA ESTRATEGIA DE LA APP QUE SÍ FUNCIONA.</b>
     *
     * <p>Analizada la app de referencia ({@code DramaLive-Android-v1.0}, {@code Api.java}):
     * su regla es de una línea:</p>
     *
     * <pre>
     * public String urlReproducible(String codigo, String idCanal) {
     *     if (!hls) return url;                                   // radio: directa
     *     return BASE + "/p/" + codigo + "/" + idCanal + "/" + n + ".m3u8";
     * }
     * </pre>
     *
     * <p>O sea: para TODAS las opciones, en el orden que da la API, se le pide el
     * manifiesto al proxy — sin mirar {@code emite}. Y funciona porque <b>el proxy
     * resuelve aunque la sonda de la API haya fallado</b>. Medido hoy:</p>
     *
     * <pre>
     * beIN 5, opción 0 → emite:false · http:null · timeout 13,3 s
     *                    /p/232425/live_tv_beinsport5/0.m3u8 → #EXTM3U válido
     * beIN 2, opción 0 → emite:false · http:null · timeout 13,1 s
     *                    /p/232425/live_tv_beinsport2/0.m3u8 → #EXTM3U válido
     * </pre>
     *
     * <p>Es decir: mi filtro de las v7.38.8–7.38.10 se estaba comiendo opciones buenas
     * porque le creía a {@code emite}. La sonda de la API es un GET con timeout de 10 s;
     * un host lento aparece como muerto y luego el proxy —que sí espera— lo resuelve.</p>
     *
     * <p><b>Orden:</b> primero las confirmadas (verde de la API), después el resto por
     * {@code n}, y de cada una la proxada delante. Se pide UN turno por opción: la
     * proxada. La página original solo queda como respaldo del proxy.</p>
     *
     * @param base   raíz de la API (sin base no hay proxada: modo local)
     * @param codigo código de país de Drama ({@code 232425})
     * @param idLive id del canal ({@code live_tv_beinsport1})
     */
    @NonNull
    static List<DramaResolucion.Opcion> aOpciones(@Nullable String base,
                                                  @Nullable String codigo,
                                                  @Nullable String idLive,
                                                  @Nullable Opciones o) {
        List<DramaResolucion.Opcion> out = new ArrayList<>();
        if (o == null) return out;
        String c = (codigo == null || codigo.trim().isEmpty()) ? o.codigo : codigo;
        String d = (idLive == null || idLive.trim().isEmpty()) ? o.idLive : idLive;

        for (OpcionApi x : o.ordenParaProbar()) {
            if (DramaResolucion.esPaginaDePortal(x.url)) continue;

            // 1) El turno que de verdad se prueba: el proxy. Vale para cualquier opción
            //    de un canal HLS, diga la API lo que diga (ver el javadoc de arriba).
            String proxada = urlPlaylist(base, c, d, x.n);
            if (proxada != null) {
                out.add(new DramaResolucion.Opcion(proxada, DramaResolucion.Tipo.DIRECTA,
                        null, null,
                        (x.emite ? "api·proxy [" : "api·proxy? [") + x.n + "] " + x.tipo,
                        false));
            }

            // 2) Respaldo: la url original. Solo si el proxy no estuviera disponible.
            if (proxada != null) continue;
            if (x.esDashCifrado()) continue;              // Widevine: imposible, no gasta turno
            DramaResolucion.Tipo t;
            if ("directa".equalsIgnoreCase(x.tipo) || DramaResolucion.esPlaylist(x.url)) {
                t = DramaResolucion.Tipo.DIRECTA;
            } else if ("marcador".equalsIgnoreCase(x.tipo) || "embed".equalsIgnoreCase(x.tipo)) {
                t = DramaResolucion.Tipo.EMBEBIDA;
            } else {
                t = DramaResolucion.Tipo.PAGINA;
            }
            // v7.39.11 — se arrastra lo que la API comprobó: http y «emite». Sin esto la
            // app pintaba embeds que la API ya sabía que daban 403 («leña blanca»).
            out.add(DramaResolucion.deApi(x.url, t, x.ua, x.referer, x.n, x.http, x.emite));
        }
        return out;
    }

    /** Atajo sin base: solo las páginas originales (para tests y para el modo sin API). */
    @NonNull
    static List<DramaResolucion.Opcion> aOpciones(@Nullable Opciones o) {
        return aOpciones(null, null, null, o);
    }

    // ───────────────────────── ajustes (nunca obligatorios) ─────────────────────────

    /** Preferencias propias: la app no mezcla esto con la fuente de canales. */
    private static final String PREFS = "api_drama";
    private static final String K_BASE = "base";

    /**
     * La raíz del proxy: SOLO la configurada a mano por el usuario.
     *
     * <p>Ya no hay base por defecto: la resolución normal vive en {@link ApiDramaLocal}.
     * Un host guardado de Render se ignora: ese servicio está suspendido. La clave
     * {@code base} en blanco ("") también lo apaga.</p>
     */
    @Nullable
    static String baseConfigurada(@Nullable android.content.Context ctx) {
        if (ctx == null) return null;
        try {
            String v = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                    .getString(K_BASE, null);
            if (v == null) return basePermitida(BASE_POR_DEFECTO);
            if (v.trim().isEmpty()) return null;
            return basePermitida(v);
        } catch (Throwable t) {
            return null;
        }
    }

    @Nullable
    static String basePermitida(@Nullable String base) {
        String recortada = recortar2(base);
        if (recortada == null || esHostRender(recortada)) return null;
        return recortada;
    }

    static boolean esHostRender(@Nullable String base) {
        if (base == null) return false;
        try {
            String host = new java.net.URL(recortar2(base)).getHost().toLowerCase(Locale.ROOT);
            return host.equals("onrender.com") || host.endsWith(".onrender.com");
        } catch (Exception e) {
            return false;
        }
    }

    /** El worker que se usó de forma interina: ya no debe colarse ni desde la memoria. */
    static boolean esProxyPropio(@Nullable String url) {
        if (url == null) return false;
        try {
            String host = new java.net.URL(url).getHost().toLowerCase(Locale.ROOT);
            return host.equals("dramalive-api-worker.plisplus.workers.dev");
        } catch (Exception e) {
            return false;
        }
    }

    /** Guarda (o borra, con null o "") la raíz de la API. */
    static void guardarBase(@Nullable android.content.Context ctx, @Nullable String base) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
                    .putString(K_BASE, base == null ? "" : base.trim()).apply();
        } catch (Throwable ignored) { }
    }

    /** Estado de la API en esta sesión del proceso. */
    private static final int SIN_PROBAR = 0, VIVA = 1, MUERTA = 2;
    private static volatile int estado = SIN_PROBAR;

    /**
     * v7.39.3 — <b>enfriamiento, no muerte.</b> Era el fallo más caro de la 7.39.2.
     *
     * <p><b>Medido en el logcat del usuario:</b> UN timeout de 12 s en el servidor remoto dejaba
     * {@code estado = MUERTA} <b>para todo el proceso</b>. A partir de ahí, cada canal
     * imprimía {@code «api: sin respuesta util … en 0 ms»} — ni siquiera lo intentaba:</p>
     *
     * <pre>
     * 14:23:13  W  no se pudo consultar (SocketTimeoutException) — no se vuelve a intentar
     * 14:25:12  D  api: sin respuesta util … en 0 ms     ← otro canal, ya rendido
     * 14:26:17  D  api: sin respuesta util … en 0 ms     ← Activity nueva, sigue rendido
     * </pre>
     *
     * <p>En beinsport8 eso dejó la carrera con dos candidatos y los dos muertos. Lo correcto
     * es lo que hace la app de referencia: reintentar. Aquí, tras un fallo se espera
     * {@link #ENFRIAMIENTO_MS} antes de volver a probar.</p>
     */
    static final long ENFRIAMIENTO_MS = 60000L;

    /**
     * v7.39.15 — <b>cuánto vale lo que la API dijo de un canal.</b>
     *
     * <p>Medido hoy: {@code /opciones} tarda entre 0,08 s y 12 s (servidor remoto lento
     * lento) y 43 s para el catálogo de temas. El usuario pide «más rápido»: si este canal
     * ya se consultó hace poco, sus servidores se usan YA y la consulta fresca entra en
     * segundo plano, sumándose a la carrera si trae algo distinto.</p>
     */
    static final long VIGENCIA_MS = 10L * 60L * 1000L;   // 10 min

    /** Cuándo se puede volver a intentar (0 = ya). */
    private static volatile long proximoIntento = 0L;

    /** ¿Toca esperar antes de volver a preguntar? */
    static boolean sesionSinApi() {
        if (estado != MUERTA) return false;
        long falta = proximoIntento - System.currentTimeMillis();
        if (falta <= 0) {
            estado = SIN_PROBAR;          // se cumplió el enfriamiento: se vuelve a probar
            return false;
        }
        return true;
    }

    /** Marca un fallo: no muerte, enfriamiento. Se vuelve a probar en un minuto. */
    static void marcarCaida() {
        estado = MUERTA;
        proximoIntento = System.currentTimeMillis() + ENFRIAMIENTO_MS;
    }

    /** Solo para pruebas: vuelve a «sin probar». */
    static void olvidarEstado() {
        estado = SIN_PROBAR;
        proximoIntento = 0L;
    }

    /**
     * ¿La API contesta ahora mismo? Se pregunta como mucho una vez por proceso (ver
     * {@link #sesionSinApi()}).
     */
    static boolean estaViva(@Nullable android.content.Context ctx) {
        if (estado == MUERTA) return false;
        if (estado == VIVA) return true;
        String b = baseConfigurada(ctx);
        if (b == null) { estado = MUERTA; return false; }
        try {
            String r = get(recortar(b) + "/salud");
            boolean ok = r != null && r.replace(" ", "").contains("\"ok\":true");
            estado = ok ? VIVA : MUERTA;
            return ok;
        } catch (Throwable t) {
            android.util.Log.d(TAG, "api drama: no responde (se sigue sin ella el resto de la sesion)");
            estado = MUERTA;
            return false;
        }
    }

    // ─────────────────── el proxy de playlist (puro y testeable) ───────────────────

    /**
     * El endpoint {@code /p/{codigo}/{id_live}/{n}.m3u8}: manifiesto HLS de UNA opción
     * concreta, con los segmentos ya reescritos a {@code /ps/…} (relativos).
     *
     * <p><b>Por qué esto es «lo mismo que la API, en Android».</b> ExoPlayer recibe una
     * url que ya lleva el UA y el Referer correctos inyectados por el proxy, así que no
     * hace falta WebView, ni cazar el manifiesto con un sniffer, ni pelearse con CORS.
     * Es la vía corta. Probado contra la API real (2026-11-18): devuelve {@code #EXTM3U}
     * con segmentos de 10 s.</p>
     *
     * @return null si faltan datos: preferimos el plan B local antes que una url rota.
     */
    @Nullable
    static String urlPlaylist(@Nullable String base, @Nullable String codigo,
                              @Nullable String idLive, int n) {
        if (n < 0) return null;
        String b = recortar2(base), c = limpio(codigo), d = limpio(idLive);
        if (b == null || c == null || d == null) return null;
        return b + "/p/" + c + "/" + d + "/" + n + ".m3u8";
    }

    /** El endpoint {@code /stream/…}: redirección directa a la url de la opción n. */
    @Nullable
    static String urlStream(@Nullable String base, @Nullable String codigo,
                            @Nullable String idLive, int n) {
        if (n < 0) return null;
        String b = recortar2(base), c = limpio(codigo), d = limpio(idLive);
        if (b == null || c == null || d == null) return null;
        return b + "/stream/" + c + "/" + d + "?n=" + n;
    }

    /**
     * Reescribe una lista de segmentos contra el proxy: {@code /ps/…} relativo → absoluto.
     * La API los emite relativos (medido), y ExoPlayer necesita absolutos si la playlist
     * se sirve desde un manifiesto en memoria.
     *
     * <p>Un {@code #EXT-X-KEY:URI="…"} también se reescribe: si el canal va cifrado en
     * ClearKey, la clave también pasa por el proxy.</p>
     */
    @NonNull
    static String reescribir(@NonNull String m3u8, @Nullable String base, @Nullable String codigo,
                             @Nullable String idLive, int n) {
        if (m3u8.isEmpty()) return m3u8;
        String b = recortar2(base), c = limpio(codigo), d = limpio(idLive);
        if (b == null || c == null || d == null || n < 0) return m3u8;
        String prefijo = b + "/ps/" + c + "/" + d + "/" + n + "/";
        String[] lineas = m3u8.split("\n", -1);
        StringBuilder out = new StringBuilder(m3u8.length() + 256);
        for (int i = 0; i < lineas.length; i++) {
            if (i > 0) out.append('\n');   // no inventar ni quitar el salto final
            String l = lineas[i].replace("\r", "").trim();
            if (l.isEmpty() || l.startsWith("#")) {
                out.append(reescribirUri(l, prefijo));
            } else if (l.startsWith("http")) {
                out.append(l);
            } else {
                // segmento relativo: unas veces viene como "/ps/…" y otras como "…js"
                String rel = l.startsWith("/") ? l.substring(1) : l;
                if (rel.startsWith("ps/")) out.append(b).append("/").append(rel);
                else out.append(prefijo).append(rel);
            }
        }
        return out.toString();
    }

    /** Reescribe el {@code URI="…"} de una etiqueta HLS (clave, init, mapa). */
    @NonNull
    private static String reescribirUri(@NonNull String linea, @NonNull String prefijo) {
        if (!linea.startsWith("#")) return linea;
        int i = linea.indexOf("URI=\"");
        if (i < 0) return linea;
        int ini = i + 5;
        int fin = linea.indexOf('"', ini);
        if (fin < 0) return linea;
        String uri = linea.substring(ini, fin);
        if (uri.startsWith("http")) return linea;
        String rel = uri.startsWith("/") ? uri.substring(1) : uri;
        String abs = rel.startsWith("ps/")
                ? prefijo.substring(0, prefijo.indexOf("/ps/") + 1) + rel
                : prefijo + rel;
        return linea.substring(0, ini) + abs + linea.substring(fin);
    }

    @Nullable
    private static String recortar2(@Nullable String s) {
        if (s == null) return null;
        String t = s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t.isEmpty() ? null : t;
    }

    @Nullable
    private static String limpio(@Nullable String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        StringBuilder o = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '-' || ch == '.') o.append(ch);
        }
        return o.length() == 0 ? null : o.toString();
    }

    // ─────────────────────────────── red ───────────────────────────────

    /**
     * Pregunta a la API qué opciones de este canal emiten. <b>Nunca lanza</b>: si algo
     * va mal devuelve null y el plan B sigue con lo que tiene.
     */
    // ─────────────── v7.39.15 — caché en disco por canal ───────────────

    /** La huella de una copia guardada: cuándo se pidió y qué se respondió. */
    static final class Guardado {
        final long cuando;
        @NonNull final String json;
        Guardado(long cuando, @NonNull String json) { this.cuando = cuando; this.json = json; }
        boolean vigente(long ahora) { return ahora - cuando <= VIGENCIA_MS; }
    }

    private static java.io.File archivoDe(@Nullable android.content.Context ctx,
                                          @NonNull String codigo, @NonNull String idLive) {
        if (ctx == null) return null;
        java.io.File dir = new java.io.File(ctx.getCacheDir(), "api-drama");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String n = limpio(codigo) + "__" + limpio(idLive) + ".json";
        return new java.io.File(dir, n);
    }

    /** Lo que la API dijo de este canal la última vez (o null). Nunca lanza. */
    @Nullable
    static Guardado loGuardado(@Nullable android.content.Context ctx,
                               @NonNull String codigo, @NonNull String idLive) {
        try {
            java.io.File f = archivoDe(ctx, codigo, idLive);
            if (f == null || !f.exists()) return null;
            java.io.FileReader r = new java.io.FileReader(f);
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
            String t = sb.toString();
            int corte = t.indexOf('\n');
            if (corte <= 0) return null;
            long cuando = Long.parseLong(t.substring(0, corte).trim());
            String json = t.substring(corte + 1);
            if (json.trim().isEmpty()) return null;
            Guardado g = new Guardado(cuando, json);
            return g.vigente(System.currentTimeMillis()) ? g : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Guarda lo que contestó la API. Nunca lanza: es una optimización, no un deber. */
    static void guardar(@Nullable android.content.Context ctx,
                        @NonNull String codigo, @NonNull String idLive, @NonNull String json) {
        try {
            java.io.File f = archivoDe(ctx, codigo, idLive);
            if (f == null) return;
            java.io.FileWriter w = new java.io.FileWriter(f);
            w.write(System.currentTimeMillis() + "\n");
            w.write(json);
            w.close();
        } catch (Throwable ignored) { }
    }

    @Nullable
    static Opciones pedirOpciones(@Nullable String base, @NonNull String codigo,
                                  @NonNull String idLive) {
        if (base == null || base.trim().isEmpty()) return null;
        // A fresh channel may be queried even if a previous query entered cooldown.
        if (sesionSinApi()) {
            android.util.Log.d(TAG, "api drama: en enfriamiento, pero esta consulta es la que"
                    + " decide el canal — se pregunta igual con tope de despertar");
            estado = SIN_PROBAR;
        }
        String url = recortar(base) + "/opciones/" + codigo + "/" + idLive;
        final int tope = TIEMPO_MS;
        try {
            String cuerpo = get(url, tope);
            crudo = cuerpo;      // v7.39.15: lo último que contestó, para la caché
            Opciones o = leerOpciones(cuerpo);
            if (o == null) {
                android.util.Log.w(TAG, "api drama: respuesta no entendible de " + url);
                marcarCaida();
                return null;
            }
            estado = VIVA;
            android.util.Log.d(TAG, "api drama: " + o.opciones.size() + " opciones de "
                    + idLive + " · emitiendo " + o.emitiendo);
            for (OpcionApi x : o.opciones) {
                android.util.Log.d(TAG, "   · [" + x.n + "] " + x.tipo + " http=" + x.http
                        + " emite=" + x.emite + " -> " + x.url);
            }
            return o;
        } catch (Throwable t) {
            android.util.Log.w(TAG, "api drama: no se pudo consultar ("
                    + t.getClass().getSimpleName() + " · tope " + tope + " ms) — se reintenta en "
                    + (ENFRIAMIENTO_MS / 1000) + " s, no se rinde la sesion");
            marcarCaida();
            return null;
        }
    }

    @NonNull
    private static String get(@NonNull String url) throws Exception {
        return get(url, TIEMPO_MS);
    }

    /** v7.39.15 — el cuerpo crudo de la última respuesta útil (para guardarla en disco). */
    @Nullable static volatile String crudo = null;

    @NonNull
    private static String get(@NonNull String url, int topeMs) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(topeMs);
            c.setReadTimeout(topeMs);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "";
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 512 * 1024) break;      // tope: no es un catálogo
            }
            in.close();
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    @NonNull
    private static String recortar(@NonNull String s) {
        String t = s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    // ─────────────────────────── utilidades JSON ───────────────────────────

    @Nullable
    private static String texto(@NonNull JsonObject o, @NonNull String k) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return null;
        try { return e.getAsString(); } catch (Throwable t) { return null; }
    }

    private static int entero(@NonNull JsonObject o, @NonNull String k, int def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (Throwable t) { return def; }
    }

    private static boolean booleano(@NonNull JsonObject o, @NonNull String k, boolean def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsBoolean(); } catch (Throwable t) { return def; }
    }
}
