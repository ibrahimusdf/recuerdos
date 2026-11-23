package dza.fut.paipo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v7.39.0 — <b>la carrera de opciones: todas a la vez, gana la que responde primero.</b>
 *
 * <p><b>El defecto que arregla, medido en el logcat del usuario</b> (2026-11-18 01:09:19
 * → 01:11:02, canal {@code live_tv_aljeriaelheddaf}):</p>
 *
 * <pre>
 * 01:09:19  glasbi da el stream directo  -> live.eighty-eight.tv:7770/elheddaf1/index.m3u8
 * 01:09:30  la API ya tiene las 4 proxadas (1,7 s de reloj) — pero nadie las mira
 * 01:09:34  timeout 15 s   (host muerto a nivel TCP)
 * 01:09:49  timeout 15 s
 * 01:10:05  timeout 15 s
 * 01:10:22  timeout 15 s   -> ExoPlayer se rinde. 63 s tirados
 * 01:11:02  ...y solo entonces se prueba la proxada [0]
 * 01:11:03  la proxada [0] responde HTTP 200 en 1 s
 * </pre>
 *
 * <p>Un minuto perdido esperando <em>en serie</em> lo que en paralelo costaba 1 s. El
 * usuario lo dijo tal cual: «el resolver debe pasar todas las options en paralelo, la que
 * responde primero la pasas al player, así demora mucho».</p>
 *
 * <p><b>Y sí se puede.</b> Las opciones no compiten por nada: son URLs distintas en hosts
 * distintos. Lo único que hay que hacer es (a) lanzarlas todas, (b) quedarse con la
 * primera que devuelve un manifiesto de verdad, (c) cerrar las demás. Eso es esta clase.</p>
 *
 * <h3>Qué cuenta como «responde»</h3>
 *
 * <p>No basta un 200: el CDN de Drama sirve la tarjeta rusa «ОТСУТСТВУЕТ ПОДПИСКА» como
 * un {@code m3u8} perfectamente válido (visto en beIN Fr1, v7.37.17) y hay portales que
 * contestan 200 con HTML. Así que se exige, en este orden:</p>
 *
 * <ol>
 *   <li>HTTP 200-299 (403/404/410 = no rotundo, se descarta en el acto);</li>
 *   <li>que la url no sea un DASH cifrado en Widevine (imposible sin licencia);</li>
 *   <li>que el cuerpo EMPIECE por {@code #EXTM3U} — leído solo el primer trozo, no el
 *       archivo entero (un directo no termina nunca);</li>
 *   <li>y que ese {@code #EXTM3U} no sea la tarjeta de aviso ({@link #esAviso}).</li>
 * </ol>
 *
 * <p>Todo lo que decide es puro y está en métodos {@code static}: se prueba en JVM sin
 * dispositivo y sin red ({@code CarreraDeOpcionesTest}, {@code docs/repro-v3912.mjs}).</p>
 *
 * <h3>Lo que NO hace</h3>
 *
 * <p>No reproduce, no toca el reproductor, no sabe de Activities. La carrera solo contesta
 * a «¿cuál de estas N urls da vídeo ahora mismo?». Quien la lanza decide qué hacer con la
 * ganadora y recibe por {@link Oyente} los descartes, para poder decir en el log por qué
 * se cayó cada una.</p>
 */
public final class CarreraDeOpciones {

    /** UA de móvil: el proxy acepta cualquiera razonable, pero se pide como un móvil. */
    public static final String UA =
            "Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    /** Tope de espera por opción. El proxy de Render a veces arranca en frío (~13 s). */
    public static final int TOPE_MS = 15000;

    /**
     * v7.39.3 — <b>tope propio para el proxy de la cadena.</b>
     *
     * <p><b>Medido en el logcat del usuario (2026-11-18).</b> El mismo {@code /p/…/0.m3u8}
     * tarda dos cosas muy distintas según Render:</p>
     *
     * <pre>
     * 13:49:24  carrera ganada en 1038 ms (Render caliente)
     * 14:25:25  descartada (timeout, 15007 ms): …/p/232425/live_tv_beinsport1/0.m3u8
     * 14:26:31  descartada (timeout, 15084 ms): …/p/232425/live_tv_beinsport1/0.m3u8
     * </pre>
     *
     * <p>Morir a los 15,0 s cuando el host tarda 15,1 s es perder el canal por 100 ms. Con
     * Render en frío la proxada necesita más margen; un CDN normal no.</p>
     */
    public static final int TOPE_PROXY_MS = 22000;

    /**
     * v7.39.3 — ¿esta url es del proxy de la cadena? Se reconoce por la forma, igual que en
     * {@link DramaResolucion#esHostDeLaCadena}: {@code /p/…} y {@code /ps/…} justo después
     * del host.
     */
    public static boolean esDelProxy(@Nullable String u) {
        if (u == null) return false;
        return u.matches("^https?://[^/]+/(p|ps)/.*");
    }

    /** El tope que le corresponde a esta url. */
    public static int topePara(@Nullable String u) {
        return esDelProxy(u) ? TOPE_PROXY_MS : TOPE_MS;
    }

    /**
     * v7.39.12 — <b>conectar y leer no son lo mismo.</b>
     *
     * <p>El logcat del usuario (Argelia 1) enseñó {@code ConnectException: Failed to connect
     * to /135.125.109.73:9000} repetido: la fuente no llegaba a conectar. Eso no es
     * lentitud, es un host que no está. Esperar 22 s de lectura en algo que no ha abierto
     * el socket es tiempo regalado.</p>
     *
     * <p>Conectar tiene su propio tope, corto y fijo: si en 6 s no hay socket, ese host no
     * está para este intento y se pasa al siguiente. La lectura conserva su margen (los
     * 15/22 s de siempre) porque un proxy en frío SÍ tarda en contestar una vez
     * conectado.</p>
     */
    public static final int TOPE_CONEXION_MS = 6000;

    /** Cuántos bytes se leen para ver si es un manifiesto. Un #EXTM3U cabe en 8. */
    static final int MUESTRA_BYTES = 4096;

    /** Cuántas opciones se lanzan a la vez. Un canal trae 3-8; el tope es por prudencia. */
    static final int MAX_A_LA_VEZ = 8;

    private CarreraDeOpciones() { }

    // ───────────────────────────── decisión (puro) ─────────────────────────────

    /**
     * v7.39.0 — <b>¿este cuerpo es un manifiesto HLS de verdad?</b>
     *
     * <p>Se mira solo el principio. Un {@code .mpd} (DASH) no es HLS y se rechaza aquí:
     * si es Widevine no hay nada que hacer sin licencia, y si no lo es, el que decide es
     * {@link #esDashCifrado} antes de llegar.</p>
     */
    public static boolean pareceManifiesto(@Nullable String cuerpo) {
        if (cuerpo == null) return false;
        String s = cuerpo.trim();
        if (s.isEmpty()) return false;
        // BOM de UTF-8 que algunos host meten delante.
        if (s.startsWith("\uFEFF")) s = s.substring(1).trim();
        if (!s.startsWith("#EXTM3U")) {
            // Un mp4/mkv directo no empieza por #EXTM3U pero TAMPOCO es basura: se
            // acepta por cabecera de contenido más abajo (Content-Type). Aquí, no.
            return false;
        }
        return !esAviso(s);
    }

    /**
     * v7.39.0 — <b>la tarjeta de aviso disfrazada de canal.</b>
     *
     * <p>Medido en beIN Fr1: el CDN sirve «ОТСУТСТВУЕТ ПОДПИСКА» (no hay suscripción) como
     * un {@code m3u8} válido, con su {@code #EXTM3U}, su {@code TARGETDURATION} y sus
     * segmentos. ExoPlayer llega a {@code STATE_READY} y el usuario ve el cartel. Si no se
     * detecta aquí, la carrera elegiría justo el servidor que no emite.</p>
     */
    public static boolean esAviso(@Nullable String cuerpo) {
        if (cuerpo == null || cuerpo.isEmpty()) return false;
        String l = cuerpo.toLowerCase(Locale.ROOT);
        return l.contains("отсутствует подписка")       // ruso: no hay suscripción
                || l.contains("no subscription")
                || l.contains("subscription required")
                || l.contains("channel is offline")
                || l.contains("/error/");                // tarjeta servida como segmento
    }

    /**
     * v7.39.0 — <b>los códigos que son un NO ROTUNDO.</b>
     *
     * <p>403/404/410 significan «esta opción no existe para ti», y reintentarla es tirar
     * el tiempo. Cualquier otro (200, 301, 500, o ninguno porque hubo timeout) NO descarta
     * nada: eso es lo aprendido en la v7.38.11 — un {@code http:null} de la sonda de la API
     * es «no lo sé», y el proxy lo resuelve igual (medido con beIN 2 y beIN 5).</p>
     */
    public static boolean esNoRotundo(int http) {
        return http == 403 || http == 404 || http == 410;
    }

    /**
     * v7.39.0 — ¿es un DASH cifrado en Widevine? Sin licencia de dispositivo no se puede
     * descifrar, así que no gasta un hueco en la carrera.
     *
     * <p>Medido: {@code starzplayarabia} ({@code _dash_enc}), {@code otte.*.aiv-cdn.net}
     * ({@code cenc.mpd}) y {@code uselector.cdn.intigral-ott.net/ADE.isml/manifest.mpd}
     * (http 299) traen su caja PSSH en el propio {@code .mpd}.</p>
     */
    public static boolean esDashCifrado(@Nullable String url, int http) {
        if (url == null) return false;
        String l = url.toLowerCase(Locale.ROOT);
        if (!l.contains(".mpd")) return false;
        if (http == 299) return true;                     // respuesta rara medida
        if (l.contains("starzplay") || l.contains("intigral")) return true;
        return l.contains("cenc") || l.contains("_enc") || l.contains("_drm")
                || l.contains("/dash/enc/") || l.contains("dash_enc");
    }

    /**
     * v7.39.0 — <b>¿merece esta url un hueco en la carrera?</b>
     *
     * <p>Se descartan sin gastar red: lo que no es http(s), lo que es un portal de vídeo
     * (YouTube y compañía, que nunca entregan el manifiesto a un WebView sin sesión) y el
     * DASH cifrado. Todo lo demás entra, <em>aunque la API lo diera por muerto</em>.</p>
     */
    public static boolean esCandidata(@Nullable DramaResolucion.Opcion o) {
        if (o == null || o.url == null) return false;
        String l = o.url.toLowerCase(Locale.ROOT);
        if (!l.startsWith("http")) return false;
        // v7.39.2 — los marcadores NO son urls: son órdenes para el redirector del sitio
        // («.LS.V2live_tv_custom_handler_…»). En el logcat del usuario cuatro de ellos
        // gastaron un hilo cada uno para morir con UnknownHostException en 1 ms. Y lo peor
        // no era el gasto: el plan B los ofrecía después como «servidor del canal».
        if (l.contains(".ls.") || l.contains("/.ls")) return false;
        if (DramaResolucion.esPaginaDePortal(o.url)) return false;
        // v7.39.4 — un EMBED no puede ganar esta carrera, y probarlo cuesta caro.
        // Medido (16:01:51.113 → 16:01:52.679): la carrera del arranque se quedó SOLO con
        // `ordernap.net/e/b11wbtzmon53m` —un iframe, no un manifiesto— y gastó 1 444 ms en
        // descubrir lo obvio mientras la proxada `/p/…/0.m3u8` (200 en 752 ms) ni siquiera
        // entró. La carrera es para manifiestos: los embeds van por su propio camino (el
        // WebView de la ventana), que es donde de verdad funcionan.
        if (DramaResolucion.clasificar(o.url, false) == DramaResolucion.Tipo.EMBEBIDA) return false;
        if (esDashCifrado(o.url, 0)) return false;
        return true;
    }

    /**
     * Recorta la lista a las que merecen un hueco, sin repetir y respetando el orden que
     * ya traía (que es el de {@link DramaResolucion#planDeAtaque}: memoria → API → Drama).
     */
    @NonNull
    public static List<DramaResolucion.Opcion> candidatas(
            @Nullable List<DramaResolucion.Opcion> plan) {
        List<DramaResolucion.Opcion> out = new ArrayList<>();
        if (plan == null) return out;
        java.util.LinkedHashSet<String> vistos = new java.util.LinkedHashSet<>();
        for (DramaResolucion.Opcion o : plan) {
            if (!esCandidata(o)) continue;
            if (!vistos.add(o.url)) continue;
            out.add(o);
            if (out.size() >= MAX_A_LA_VEZ) break;
        }
        return out;
    }

    // ───────────────────────────── la sonda (red) ─────────────────────────────

    /** Lo que contestó una opción. Se devuelve también en los descartes, para el log. */
    public static final class Respuesta {
        public final DramaResolucion.Opcion opcion;
        public final int http;          // 0 = no hubo respuesta (timeout, DNS, TLS…)
        public final boolean gana;
        public final String motivo;
        public final long ms;

        Respuesta(DramaResolucion.Opcion opcion, int http, boolean gana, String motivo, long ms) {
            this.opcion = opcion;
            this.http = http;
            this.gana = gana;
            this.motivo = motivo;
            this.ms = ms;
        }

        @Override public String toString() {
            return (gana ? "GANA " : "no   ") + http + " " + ms + "ms " + motivo
                    + " → " + (opcion == null ? "?" : opcion.url);
        }
    }

    /**
     * v7.39.3 — <b>lo que la carrera ya sabe y el reproductor necesita.</b>
     *
     * <p>Medido en el logcat del usuario: la carrera descartó {@code primetv…/mono.tbin.m3u8}
     * por 403 a los <b>175 ms</b>… y el reproductor siguió reintentándolo 4 veces (4 s) y
     * luego 40 s de WebView. Quien sondea sabe algo que el reproductor no puede adivinar;
     * esto es el puente.</p>
     */
    public static final class Descartes {
        private final java.util.Set<String> urls =
                java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

        public void apuntar(@Nullable String url) {
            if (url != null && !url.isEmpty()) urls.add(url);
        }

        /** ¿Esta url ya se descartó con un NO rotundo (o murió) en esta generación? */
        public boolean estaMuerta(@Nullable String url) {
            return url != null && urls.contains(url);
        }

        public void limpiar() { urls.clear(); }

        public int tamano() { return urls.size(); }
    }

    /** Quien lanza la carrera recibe aquí la ganadora y los descartes. */
    public interface Oyente {
        /** La primera que dio manifiesto. Llega UNA vez. En el hilo de la carrera. */
        void ganadora(@NonNull Respuesta r);
        /** Un descarte, con su motivo. Puede llegar después de {@link #ganadora}. */
        void descartada(@NonNull Respuesta r);
        /** No quedó ninguna. Llega solo si además no hubo ganadora. */
        void ninguna(@NonNull List<Respuesta> intentos);
    }

    /**
     * v7.39.0 — <b>lanza todas las opciones a la vez y devuelve la primera que responde.</b>
     *
     * <p>Bloquea al que la llama (llámala desde un hilo de fondo). Abre un hilo por opción,
     * se queda con la primera que da manifiesto y cierra el resto: las que sigan esperando
     * se salen solas al ver {@code cerrada} puesto, sin esperar su timeout.</p>
     *
     * @param candidatas ya filtradas por {@link #candidatas}
     * @param oyente     recibe ganadora y descartes (puede ser {@code null} si no interesa)
     * @return la ganadora, o {@code null} si no hubo ninguna
     */
    @Nullable
    public static Respuesta correr(@NonNull List<DramaResolucion.Opcion> candidatas,
                                   @Nullable final Oyente oyente) {
        return correrConAmpliacion(candidatas, null, oyente);
    }

    /**
     * v7.39.12 — <b>la carrera que acepta refuerzos mientras corre</b> (punto 2 del pedido).
     *
     * <p>La API puede contestar a mitad: en el logcat de Argelia 1 tardó ~12,5 s, con la
     * carrera ya lanzada. Sus opciones son probablemente las mejores (son las que el
     * proveedor acaba de validar), así que esperar a que la carrera muera para probarlas
     * es perder el canal. Aquí se sondean por tandas y, entre tanda y tanda, se recoge lo
     * que haya llegado a {@code refuerzos}.</p>
     *
     * @param refuerzos cola compartida donde otro hilo deja opciones nuevas (puede ser null)
     */
    @Nullable
    public static Respuesta correrConAmpliacion(@NonNull List<DramaResolucion.Opcion> candidatas,
                                                @Nullable final java.util.List<DramaResolucion.Opcion> refuerzos,
                                                @Nullable final Oyente oyente) {
        final int n = candidatas.size();
        if (n == 0) {
            if (oyente != null) oyente.ninguna(new ArrayList<Respuesta>());
            return null;
        }
        final AtomicBoolean cerrada = new AtomicBoolean(false);
        final AtomicInteger quedan = new AtomicInteger(n);
        final Object candado = new Object();
        final Respuesta[] ganadora = new Respuesta[1];
        final List<Respuesta> intentos =
                java.util.Collections.synchronizedList(new ArrayList<Respuesta>());
        // v7.39.12 — punto 4 del pedido: las conexiones VIVAS, para cortarlas de verdad.
        final List<HttpURLConnection> vivas =
                java.util.Collections.synchronizedList(new ArrayList<HttpURLConnection>());

        final java.util.Set<String> yaLanzadas = new java.util.LinkedHashSet<>();
        for (DramaResolucion.Opcion o : candidatas) if (o != null && o.url != null) yaLanzadas.add(o.url);
        lanzarTanda(candidatas, cerrada, vivas, intentos, quedan, candado, ganadora, oyente, yaLanzadas);

        // Se espera a que haya ganadora o a que todas hayan terminado. v7.39.12: al salir
        // la primera tanda, si quedan refuerzos se lanzan y se sigue esperando.
        long limite = System.currentTimeMillis() + TOPE_PROXY_MS + 3000L;   // v7.39.3
        while (true) {
            synchronized (candado) {
                while (ganadora[0] == null && quedan.get() > 0) {
                    long falta = limite - System.currentTimeMillis();
                    if (falta <= 0) break;
                    try { candado.wait(Math.min(falta, 250L)); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (ganadora[0] != null) break;
            java.util.List<DramaResolucion.Opcion> nuevas = recoger(refuerzos, yaLanzadas);
            if (nuevas.isEmpty()) {
                if (quedan.get() <= 0 || System.currentTimeMillis() >= limite) break;
                // nada nuevo todavía: se sigue esperando a las que están en vuelo
                synchronized (candado) {
                    long falta = limite - System.currentTimeMillis();
                    if (falta <= 0) break;
                    try { candado.wait(Math.min(falta, 250L)); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt(); break;
                    }
                }
                continue;
            }
            if (oyente != null) {
                StringBuilder sb = new StringBuilder();
                for (DramaResolucion.Opcion o : nuevas) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(o.url);
                }
                System.out.println("carrera: +" + nuevas.size() + " refuerzos en marcha -> " + sb);
            }
            quedan.addAndGet(nuevas.size());
            lanzarTanda(nuevas, cerrada, vivas, intentos, quedan, candado, ganadora, oyente, yaLanzadas);
        }
        cerrada.set(true);                       // que las demás no esperen su timeout
        // v7.39.12 — y CORTARLAS. Poner la bandera no interrumpe un read() bloqueado: el
        // hilo sigue ocupando su conexión hasta que expira su tope (en el logcat, una
        // sonda seguía viva 20 s después de que la carrera ya tuviera ganadora).
        cortarTodas(vivas);
        if (ganadora[0] == null && oyente != null) oyente.ninguna(intentos);
        return ganadora[0];
    }

    /**
     * Pide una url y dice si da manifiesto. Nunca lanza.
     *
     * <p>Lee solo {@link #MUESTRA_BYTES} del cuerpo: un directo no termina nunca y leerlo
     * entero era esperar para siempre. Con la cabecera basta.</p>
     */
    @NonNull
    static Respuesta sondear(@NonNull DramaResolucion.Opcion op,
                             @NonNull AtomicBoolean cerrada) {
        return sondear(op, cerrada, null);
    }

    /**
     * v7.39.12 — igual, pero registrando la conexión en {@code vivas} para poder
     * <b>cortarla de verdad</b> cuando otra gane (punto 4 del pedido).
     *
     * <p>Cambiar una bandera no interrumpe una lectura bloqueada: el hilo se queda en
     * {@code read()} hasta que expira su tope. Cerrar la conexión sí lanza la excepción en
     * ese hilo y lo saca en el acto.</p>
     */
    @NonNull
    static Respuesta sondear(@NonNull DramaResolucion.Opcion op,
                             @NonNull AtomicBoolean cerrada,
                             @Nullable java.util.List<HttpURLConnection> vivas) {
        long t0 = System.currentTimeMillis();
        final int topeLectura = topePara(op.url);   // v7.39.3: el proxy tiene su propio margen
        long tConexion = 0L;
        boolean conectada = false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(op.url).openConnection();
            c.setConnectTimeout(TOPE_CONEXION_MS);   // v7.39.12: conectar es otra cosa
            c.setReadTimeout(topeLectura);
            if (vivas != null) vivas.add(c);
            c.setInstanceFollowRedirects(true);
            // v7.39.15 — las opciones resueltas DENTRO de la app traen el UA exacto
            // que el proveedor devolvió con el manifiesto (medido: Chrome/149 Macintosh).
            // Mandar el genérico aquí hacía que la sonda viera 403 y descartara justo
            // el servidor bueno antes de que ExoPlayer pudiera probarlo con su UA.
            String ua = DramaResolucion.pareceUnUa(op.ua) ? op.ua : UA;
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "*/*");
            if (op.referer != null && !op.referer.isEmpty()) {
                c.setRequestProperty("Referer", op.referer);
            }
            if (cerrada.get()) {
                return new Respuesta(op, 0, false, "ya habia ganadora", 0);
            }
            int http = c.getResponseCode();
            conectada = true;
            tConexion = System.currentTimeMillis() - t0;
            long ms = tConexion;
            if (esNoRotundo(http)) {
                return new Respuesta(op, http, false, "no rotundo", ms);
            }
            if (http < 200 || http > 299) {
                return new Respuesta(op, http, false, "http " + http, ms);
            }
            String tipo = c.getContentType();
            if (tipo != null && tipo.toLowerCase(Locale.ROOT).startsWith("video/")) {
                // Un mp4 servido tal cual: no hay #EXTM3U que leer, pero es vídeo.
                return new Respuesta(op, http, true, "video directo", ms);
            }
            String cabeza = leerCabeza(c);
            if (pareceManifiesto(cabeza)) {
                return new Respuesta(op, http, true, "manifiesto #EXTM3U", ms);
            }
            if (esAviso(cabeza)) {
                return new Respuesta(op, http, false, "tarjeta de aviso", ms);
            }
            return new Respuesta(op, http, false, "no es manifiesto", ms);
        } catch (Throwable t) {
            long ms = System.currentTimeMillis() - t0;
            // v7.39.12 — «no conectó» se distingue de «conectó y no contestó»: lo primero
            // es un host que no está y no merece reintento en este intento; lo segundo
            // puede ser lentitud pasajera.
            if (!conectada && esFalloDeConexion(t)) {
                return new Respuesta(op, 0, false, "sin conexion", ms);
            }
            String m = t.getClass().getSimpleName();
            if (t.getMessage() != null && t.getMessage().contains("timeout")) m = "timeout";
            return new Respuesta(op, 0, false, m, ms);
        } finally {
            if (c != null) {
                if (vivas != null) vivas.remove(c);
                try { c.disconnect(); } catch (Throwable ignored) { }
            }
        }
    }

    /** v7.39.12 — lanza una tanda de sondeos (uno por opción). */
    private static void lanzarTanda(@NonNull List<DramaResolucion.Opcion> tanda,
                                    @NonNull AtomicBoolean cerrada,
                                    @NonNull List<HttpURLConnection> vivas,
                                    @NonNull List<Respuesta> intentos,
                                    @NonNull AtomicInteger quedan,
                                    @NonNull Object candado,
                                    @NonNull Respuesta[] ganadora,
                                    @Nullable Oyente oyente,
                                    @NonNull java.util.Set<String> yaLanzadas) {
        for (DramaResolucion.Opcion op : tanda) {
            if (op == null || op.url == null) { quedan.decrementAndGet(); continue; }
            Thread h = new Thread(new Runnable() {
                @Override public void run() {
                    Respuesta r = sondear(op, cerrada, vivas);
                    intentos.add(r);
                    if (r.gana && cerrada.compareAndSet(false, true)) {
                        // v7.39.12 — en cuanto hay ganadora, las demás se cortan YA: no
                        // se esperan a que el bucle principal salga del wait.
                        cortarTodas(vivas);
                        synchronized (candado) { ganadora[0] = r; candado.notifyAll(); }
                        if (oyente != null) oyente.ganadora(r);
                    } else if (!r.gana) {
                        if (oyente != null) oyente.descartada(r);
                    }
                    if (quedan.decrementAndGet() == 0) {
                        synchronized (candado) { candado.notifyAll(); }
                    }
                }
            }, "carrera-" + (yaLanzadas.size()));
            h.setDaemon(true);
            h.start();
        }
        synchronized (candado) { candado.notifyAll(); }
    }

    /** v7.39.12 — vacía la cola de refuerzos quedándose solo con lo que no se lanzó ya. */
    @NonNull
    static List<DramaResolucion.Opcion> recoger(@Nullable java.util.List<DramaResolucion.Opcion> refuerzos,
                                                @NonNull java.util.Set<String> yaLanzadas) {
        List<DramaResolucion.Opcion> nuevas = new ArrayList<>();
        if (refuerzos == null) return nuevas;
        synchronized (refuerzos) {
            for (DramaResolucion.Opcion o : refuerzos) {
                if (o == null || o.url == null) continue;
                if (!esCandidata(o)) continue;
                if (!yaLanzadas.add(o.url)) continue;
                nuevas.add(o);
            }
            refuerzos.clear();
        }
        if (nuevas.size() > MAX_A_LA_VEZ) return new ArrayList<>(nuevas.subList(0, MAX_A_LA_VEZ));
        return nuevas;
    }

    /** v7.39.12 — desconecta todas las sondeos vivos. No lanza. */
    static void cortarTodas(@Nullable List<HttpURLConnection> vivas) {
        if (vivas == null) return;
        List<HttpURLConnection> copia;
        synchronized (vivas) { copia = new ArrayList<>(vivas); }
        for (HttpURLConnection c : copia) {
            try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /**
     * v7.39.12 — ¿este fallo es de CONEXIÓN (no se llegó a hablar con el servidor)?
     *
     * <p>{@code ConnectException}, {@code NoRouteToHost}, {@code UnknownHost} y los
     * timeout de conexión. En los cuatro casos reintentar en el mismo intento es tirar
     * tiempo: el host no está.</p>
     */
    static boolean esFalloDeConexion(@Nullable Throwable t) {
        if (t == null) return false;
        for (Throwable x = t; x != null; x = x.getCause()) {
            if (x instanceof java.net.ConnectException) return true;
            if (x instanceof java.net.NoRouteToHostException) return true;
            if (x instanceof java.net.UnknownHostException) return true;
            if (x instanceof java.net.SocketTimeoutException
                    && x.getMessage() != null
                    && x.getMessage().toLowerCase(Locale.ROOT).contains("connect")) return true;
            if (x == x.getCause()) break;
        }
        return false;
    }

    /** Lee como mucho {@link #MUESTRA_BYTES} del cuerpo, en UTF-8, sin cerrar el socket
     *  a medias de forma brusca (el disconnect del finally se encarga). */
    @Nullable
    static String leerCabeza(@NonNull HttpURLConnection c) {
        InputStream in = null;
        try {
            in = c.getInputStream();
            byte[] buf = new byte[MUESTRA_BYTES];
            int leido = 0;
            while (leido < buf.length) {
                int r = in.read(buf, leido, buf.length - leido);
                if (r < 0) break;
                leido += r;
            }
            if (leido <= 0) return null;
            return new String(buf, 0, leido, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) { } }
        }
    }
}
