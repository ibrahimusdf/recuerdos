package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Scanner;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Arreglo del resolver de películas (2026-11-23): los fallos que dejaban una
 * película sin stream aunque el servidor estaba bien.
 *
 * <ol>
 *   <li>El filtro de falsos de {@link StreamResolver} era "contiene": marcaba
 *       falso cualquier .m3u8 cuya URL contuviera "ad" (adaptive, un token
 *       hex con "deadbeef"…). Ahora exige segmento delimitado, como ya hacía
 *       PelisStreamResolver.</li>
 *   <li>Películas con la config como JSON escapado ({@code https:\/\/…}) o con
 *       el player empaquetado (vidhide/vimeos) no se resolvían por OkHttp:
 *       no se desescapaba {@code \/} y el packer solo se LOGUEABA. Ahora se
 *       desescapa y se desempaqueta con {@link JsUnpacker}.</li>
 *   <li>El puente WASM de vsembed descartaba todo stream que no se llamara
 *       {@code master.m3u8} (un {@code index.m3u8} válido moría en vacío).</li>
 *   <li>El límite de la ficha (25 s) era menor que el plazo interno del
 *       WebView (28 s): la estrategia lenta nunca podía ganar, y encima se
 *       reintentaba. Ahora 35 s y sin reintento tras timeout.</li>
 *   <li>{@code getBaseUrl}/{@code origen} perdían el puerto del Referer.</li>
 *   <li>{@code ?r=<base64>&extra=1} no se decodificaba por culpa del &amp;.</li>
 * </ol>
 */
public class ResolverPeliculasTest {

    // ─────────────────── 1. filtro de falsos delimitado ───────────────────

    @Test
    public void noRechazaStreamsLegitimosConAdEnElTexto() {
        assertTrue(StreamResolver.isRealStream(
                "https://cdn.example.com/hls/adaptive/index.m3u8"));
        assertTrue(StreamResolver.isRealStream(
                "https://stream.example.net/live/master.m3u8?token=9f3ade71bc04d5"));
        assertTrue(StreamResolver.isRealStream(
                "https://vimeos.net/hls/abc123/master.m3u8?t=deadbeef99"));
        assertTrue(StreamResolver.isRealStream(
                "https://cdn.example.com/hls/real/master.m3u8?sig=xyz123"));
    }

    @Test
    public void sigueRechazandoLosFalsosDeVerdad() {
        assertFalse(StreamResolver.isRealStream(
                "https://example.com/ads/preroll.m3u8"));
        assertFalse(StreamResolver.isRealStream(
                "https://example.com/tracking/beacon.m3u8?x=1"));
        assertFalse(StreamResolver.isRealStream(
                "https://example.com/ad/ima/video.m3u8"));
        assertNull(StreamResolver.isRealStream(null) ? "x" : null);
    }

    @Test
    public void pelisStreamFakeTambienEsDelimitado() {
        assertTrue(PelisStreamResolver.looksLikeStream(
                "https://cdn.example.com/hls/adaptive/index.m3u8?token=deadbeef"));
        assertFalse(PelisStreamResolver.looksLikeStream(
                "https://example.com/ads/preroll.m3u8"));
        assertFalse(PelisStreamResolver.looksLikeStream(null));
        assertFalse(PelisStreamResolver.looksLikeStream(""));
    }

    @Test
    public void primerM3u8RealSaltaElFalsoYDesescapa() {
        String texto = "{\"ad\":\"https://example.com/ads/preroll.m3u8\","
                + "\"file\":\"https:\\/\\/cdn.real.com\\/master.m3u8?token=ad12\"}";
        String limpio = StreamResolver.limpiarHtml(texto);
        assertEquals("https://cdn.real.com/master.m3u8?token=ad12",
                StreamResolver.primerM3u8Real(limpio));
        assertNull(StreamResolver.primerM3u8Real(null));
        assertNull(StreamResolver.primerM3u8Real("<html>sin streams</html>"));
    }

    @Test
    public void findStreamSaltaElFalso() {
        String texto = "src=\"https://example.com/ads/preroll.m3u8\" "
                + "file:\"https://cdn.real.com/hls/index.m3u8?token=abc\"";
        assertEquals("https://cdn.real.com/hls/index.m3u8?token=abc",
                PelisStreamResolver.findStream(texto));
    }

    // ─────────────────── 5. puerto en el origen ───────────────────

    @Test
    public void elOrigenConservaElPuerto() throws Exception {
        assertEquals("http://127.0.0.1:4000/",
                StreamResolver.origenConPuerto(
                        new java.net.URL("http://127.0.0.1:4000/play/a07j")));
        assertEquals("http://181.205.130.194:4000",
                PelisStreamResolver.getBaseUrl(
                        "http://181.205.130.194:4000/play/a07j"));
        assertEquals("https://embed69.org:8443/",
                Embed69Resolver.origen("https://embed69.org:8443/f/tt1/"));
        assertEquals("https://vimeos.net",
                PelisStreamResolver.getBaseUrl("https://vimeos.net/embed/x.html"));
    }

    @Test
    public void resolveUrlProtocoloRelativaYPuerto() {
        assertEquals("https://cdn.example.com/x.m3u8",
                PelisStreamResolver.resolveUrl(
                        "https://a.example.com:8443/dir/page",
                        "//cdn.example.com/x.m3u8"));
        assertEquals("https://a.example.com:8443/abs/path.m3u8",
                PelisStreamResolver.resolveUrl(
                        "https://a.example.com:8443/dir/page", "/abs/path.m3u8"));
        assertEquals("https://a.example.com:8443/dir/embed/player.php?id=1",
                PelisStreamResolver.resolveUrl(
                        "https://a.example.com:8443/dir/page",
                        "embed/player.php?id=1"));
    }

    // ─────────────────── 6. ?r= con parámetros externos ───────────────────

    @Test
    public void extractRealUrlDecodificaConParamExterno() throws Exception {
        String inner = "https://cdn.example.com/master.m3u8?token=abc";
        String b64 = Base64.getEncoder()
                .encodeToString(inner.getBytes(StandardCharsets.UTF_8));
        assertEquals(inner, StreamResolver.extractRealUrl(
                "https://wrapper.example/repro.html?r=" + b64));
        assertEquals(inner, StreamResolver.extractRealUrl(
                "https://wrapper.example/repro.html?r=" + b64 + "&src=home"));
        assertEquals(inner, PelisStreamResolver.extractRealUrl(
                "https://wrapper.example/repro.html?r=" + b64 + "&src=home"));
        // Sin ?r= no se toca nada; con http directo tampoco.
        assertEquals("https://x.example/p.html",
                StreamResolver.extractRealUrl("https://x.example/p.html"));
        assertEquals("https://cdn.example.com/directo.m3u8",
                PelisStreamResolver.extractRealUrl(
                        "https://w.example/?r=https://cdn.example.com/directo.m3u8"));
    }

    @Test
    public void decodificaBase64UrlSinPadding() throws Exception {
        String inner = "https://cdn.example.com/master.m3u8?x=>>>???";
        String url = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(inner.getBytes(StandardCharsets.UTF_8));
        assertEquals(inner, PelisStreamResolver.decodificarBase64(url));
        assertNull(PelisStreamResolver.decodificarBase64("no es b64!!"));
        assertNull(PelisStreamResolver.decodificarBase64(null));
    }

    // ─────────────────── 3. puente WASM ───────────────────

    @Test
    public void elDecryptAceptaIndexYMaster() {
        List<String> urls = PelisStreamResolver.extraerUrlsDecrypt(
                "[\"https://cdn.example.com/hls/index.m3u8?token=abc\"]");
        assertEquals(1, urls.size());
        assertEquals("https://cdn.example.com/hls/index.m3u8?token=abc", urls.get(0));

        urls = PelisStreamResolver.extraerUrlsDecrypt(
                "[\"https://cdn.example.com/hls/master.m3u8?token=abc\","
                        + "\"https://example.com/ads/preroll.m3u8\"]");
        assertEquals(1, urls.size());
        assertTrue(urls.get(0).contains("master.m3u8"));

        // Escapado en JSON: https:\/\/…
        urls = PelisStreamResolver.extraerUrlsDecrypt(
                "[\"https:\\/\\/cdn.example.com\\/index.m3u8?token=abc\"]");
        assertEquals(1, urls.size());
        assertEquals("https://cdn.example.com/index.m3u8?token=abc", urls.get(0));

        assertTrue(PelisStreamResolver.extraerUrlsDecrypt("[]").isEmpty());
        assertTrue(PelisStreamResolver.extraerUrlsDecrypt(null).isEmpty());
    }

    // ─────────────────── Embed69: descifrado real y tolerante ───────────────────

    private static byte[] sha256(String s) throws Exception {
        return MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject embed69Real() throws Exception {
        try (InputStream in = ResolverPeliculasTest.class.getResourceAsStream(
                "/embed69_real.json")) {
            assertNotNull("falta test/resources/embed69_real.json", in);
            String txt = new Scanner(in, StandardCharsets.UTF_8.name())
                    .useDelimiter("\\A").next();
            return JsonParser.parseString(txt).getAsJsonObject();
        }
    }

    @Test
    public void descifrarUsaElMetodoRealConElFixtureReal() throws Exception {
        byte[] clave = sha256("aac8c4de6c6c683473fe80ceca05356e6d07665b9850a0db");
        String cifrado = embed69Real().getAsJsonArray("dataLink").get(0)
                .getAsJsonObject().getAsJsonArray("sortedEmbeds").get(2)
                .getAsJsonObject().get("link").getAsString();
        // El método REAL del resolver (antes el test replicaba la lógica).
        assertEquals("https://morencius.com/embed/ia3jv3zo7u8k",
                Embed69Resolver.descifrar(cifrado, clave));
    }

    @Test
    public void descifrarAceptaBase64UrlYBasuraInicial() throws Exception {
        byte[] clave = sha256("clave-de-prueba-para-el-resolver-0123456789");
        String cifrado = cifrarComoEmbed69("`https://morencius.com/embed/abc123", clave);
        // tal cual
        assertEquals("https://morencius.com/embed/abc123",
                Embed69Resolver.descifrar(cifrado, clave));
        // base64url sin padding
        String urlSafe = cifrado.replace('+', '-').replace('/', '_')
                .replaceAll("=+$", "");
        assertEquals("https://morencius.com/embed/abc123",
                Embed69Resolver.descifrar(urlSafe, clave));
    }

    /** Cifrado espejo del resolver: IV aleatorio fijo + AES-CBC/PKCS5. */
    private static String cifrarComoEmbed69(String claro, byte[] clave)
            throws Exception {
        byte[] iv = new byte[16];
        for (int i = 0; i < iv.length; i++) iv[i] = (byte) (i + 1);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(clave, 0, 32, "AES"),
                new IvParameterSpec(iv));
        byte[] ct = c.doFinal(claro.getBytes(StandardCharsets.UTF_8));
        byte[] raw = new byte[16 + ct.length];
        System.arraycopy(iv, 0, raw, 0, 16);
        System.arraycopy(ct, 0, raw, 16, ct.length);
        return Base64.getEncoder().encodeToString(raw);
    }

    @Test
    public void limpiarCierreRecortaElFinalDelJs() {
        assertEquals("https://x.example/master.m3u8?t=1",
                Embed69Resolver.limpiarCierreUrl("https://x.example/master.m3u8?t=1)"));
        assertEquals("https://x.example/master.m3u8",
                Embed69Resolver.limpiarCierreUrl("https://x.example/master.m3u8`,"));
        assertEquals("https://x.example/master.m3u8?t=a;b=1",
                Embed69Resolver.limpiarCierreUrl("https://x.example/master.m3u8?t=a;b=1"));
        assertNull(Embed69Resolver.limpiarCierreUrl(null));
    }

    // ─────────────────── M3u8PelisResolver.esValido ───────────────────

    @Test
    public void esValidoAceptaMasterConToken() {
        M3u8PelisResolver.M3u8Result r = new M3u8PelisResolver.M3u8Result();
        r.m3u8Url = "https://cdn.example.com/master.m3u8?token=eyJhbGciOiJIUzI1NiJ9.x.y";
        assertTrue(r.esValido());
        r.m3u8Url = "https://cdn.example.com/MASTER.M3U8?TOKEN=ABC";
        assertTrue(r.esValido());
        r.m3u8Url = "";
        assertFalse(r.esValido());
        r.embedUrl = "https://vidsrc.sh/embed/movie?imdb=tt0111161&ds_lang=es";
        assertTrue(r.esValido());
    }

    // ─────────────────── JsUnpacker: escapes unicode ───────────────────

    @Test
    public void elUnpackerTraduceEscapesUnicodeYNewline() {
        String bs = "\\";
        String packed = "eval(function(p,a,c,k,e,r){}('https:"
                + bs + "u002F" + bs + "u002Fcdn.example.com"
                + bs + "u002Fmaster.m3u8',62,0,'x'.split('|'),0,{}))";
        String block = JsUnpacker.extractPackedBlock(packed);
        assertNotNull(block);
        String out = JsUnpacker.unpack(block);
        assertTrue("salida: " + out,
                out.contains("https://cdn.example.com/master.m3u8"));
    }

    // ─────────────────── contratos de fuente (regresiones) ───────────────────

    private static String fuente(String archivo) {
        String r = "dza/fut/paipo/" + archivo;
        try (InputStream in = ResolverPeliculasTest.class.getClassLoader()
                .getResourceAsStream(r)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ignore) { }
        java.io.File f = new java.io.File("src/main/java/dza/fut/paipo/" + archivo);
        if (!f.isFile()) f = new java.io.File("app/src/main/java/dza/fut/paipo/" + archivo);
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new AssertionError("no encuentro la fuente de " + archivo + ": " + e);
        }
    }

    @Test
    public void contratosDelArregloQuedanEnLaFuente() {
        String pelis = fuente("PelisStreamResolver.java");
        assertTrue("deepExtract desescapa \\/",
                pelis.contains("replace(\"\\\\/\", \"/\")"));
        assertTrue("deepExtract desempaqueta el packer",
                pelis.contains("JsUnpacker.unpack(packed)"));
        assertTrue("el puente WASM ya no exige master.m3u8",
                pelis.contains("extraerUrlsDecrypt(jsonArray)")
                        && !pelis.contains("u.contains(\"master.m3u8\")"));

        String detalle = fuente("PelisDetailActivity.java");
        assertTrue("limite mayor que el plazo interno (31 s)",
                detalle.contains("resolverConLimite(url, 35_000)"));
        assertFalse("fuera el limite de 25 s", detalle.contains("25_000"));
        assertTrue("sin reintento tras timeout",
                detalle.contains("catch (java.util.concurrent.TimeoutException te)"));

        String player = fuente("PlayerActivity.java");
        assertTrue("el pre-warm usa el despacho completo",
                player.contains("resolverSegunUrl(cx, url,"));
        assertTrue("existe el despacho estatico compartido",
                player.contains("static StreamResolver.StreamResult resolverSegunUrl("));
    }
}
