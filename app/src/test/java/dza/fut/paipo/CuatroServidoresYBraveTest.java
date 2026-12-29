package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;

/**
 * Los 4 servidores de una película y el rescate en el navegador (Brave).
 *
 * <p>La lista inmediata se construye con los ids del catálogo (embed69 +
 * vidsrc). Los otros dos servidores no se inventan: salen del objeto
 * {@code "embeds"} que el propio sitio devuelve en PlayPaste
 * ({@link M3u8PelisResolver#resolverServidores}), se fusionan sin duplicar
 * ({@link PelisServidores#fusionar}) y, si ninguno resuelve a stream, el
 * diálogo los enseña para reproducir en la app o abrirlos en Brave
 * ({@link NavegadorExterno}).</p>
 *
 * <p>Sin red y sin Android: parseo puro, fusión pura y contratos de fuente.</p>
 */
public class CuatroServidoresYBraveTest {

    /** Película con IMDb, como las del catálogo. */
    private static PelisItem peli(String playId) {
        PelisItem it = new PelisItem();
        it.tipo = PelisItem.TIPO_PELICULA;
        it.slug = "x";
        it.titulo = "Titulo";
        it.playId = playId;
        return it;
    }

    // ------------------------------------------------- extraerEmbedsDelJson

    @Test
    public void parseaLosCuatroEmbedsEnOrdenYDesescapa() {
        String json = "{\"title\":\"X\",\"embeds\":{"
                + "\"alt\":\"https:\\/\\/vimeus.com\\/e\\/movie?tmdb=550&view_key=abc123\","
                + "\"alt1\":\"https:\\/\\/embed69.org\\/f\\/tt0133093\\/\","
                + "\"alt2\":\"https:\\/\\/vidsrc.sh\\/embed\\/movie?imdb=tt0133093&ds_lang=es\","
                + "\"alt3\":\"https:\\/\\/vsembed.ru\\/vs_src.php?type=movie&id=tt0133093\""
                + "}}";
        LinkedHashMap<String, String> embeds = M3u8PelisResolver.extraerEmbedsDelJson(json);
        assertEquals(Arrays.asList("alt", "alt1", "alt2", "alt3"),
                Arrays.asList(embeds.keySet().toArray(new String[0])));
        assertEquals("https://vimeus.com/e/movie?tmdb=550&view_key=abc123", embeds.get("alt"));
        assertEquals("https://embed69.org/f/tt0133093/", embeds.get("alt1"));
        assertEquals("https://vidsrc.sh/embed/movie?imdb=tt0133093&ds_lang=es", embeds.get("alt2"));
        assertEquals("https://vsembed.ru/vs_src.php?type=movie&id=tt0133093", embeds.get("alt3"));
    }

    @Test
    public void desescapaAmpersandYUnicode() {
        String json = "{\"embeds\":{\"alt\":\"https://x.net/e?a=1&amp;b=2\","
                + "\"alt1\":\"https:\\/\\/y.net\\/e?a=1\\u0026b=2\"}}";
        LinkedHashMap<String, String> embeds = M3u8PelisResolver.extraerEmbedsDelJson(json);
        assertEquals("https://x.net/e?a=1&b=2", embeds.get("alt"));
        assertEquals("https://y.net/e?a=1&b=2", embeds.get("alt1"));
    }

    @Test
    public void sinEmbedsNoHayServidoresDelSitio() {
        assertTrue(M3u8PelisResolver.extraerEmbedsDelJson(null).isEmpty());
        assertTrue(M3u8PelisResolver.extraerEmbedsDelJson("").isEmpty());
        assertTrue(M3u8PelisResolver.extraerEmbedsDelJson("{\"stream\":\"https://s.net/a.m3u8\"}").isEmpty());
        assertTrue(M3u8PelisResolver.extraerEmbedsDelJson("{\"embeds\":{}}").isEmpty());
    }

    @Test
    public void ignoraLosValoresQueNoSonHttpYRespetaLlavesEnCadenas() {
        // Una llave dentro de una URL no debe cerrar el objeto a la mitad,
        // y un valor que no es http no cuenta como servidor.
        String json = "{\"embeds\":{\"alt\":\"https://x.net/e?x={1}\","
                + "\"alt1\":\"ftp://no-es-web\","
                + "\"alt3\":\"https://vsembed.ru/vs_src.php?type=movie\"}}";
        LinkedHashMap<String, String> embeds = M3u8PelisResolver.extraerEmbedsDelJson(json);
        assertEquals(Arrays.asList("alt", "alt3"),
                Arrays.asList(embeds.keySet().toArray(new String[0])));
    }

    // ------------------------------------------------------------ fusionar

    /** Los embeds típicos del sitio para tt0133093 (alt=vimeus Latino…). */
    private static LinkedHashMap<String, String> embedsTipicos() {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put("alt", "https://vimeus.com/e/movie?tmdb=550&view_key=abc123");
        m.put("alt1", "https://embed69.org/f/tt0133093/");            // ya está (síncrono)
        m.put("alt2", "https://vidsrc.sh/embed/movie?imdb=tt0133093&ds_lang=es"); // ya está
        m.put("alt3", "https://vsembed.ru/vs_src.php?type=movie&id=tt0133093");
        return m;
    }

    @Test
    public void fusionarCompletaLosCuatroSinDuplicar() {
        PelisServidores.Servidores s =
                PelisServidores.servidoresDe(peli("tt0133093"), null, null);
        assertEquals(2, s.opciones.size());
        PelisServidores.fusionar(s, embedsTipicos());
        assertEquals(Arrays.asList(
                        PelisServidores.NOMBRE_EMBED69,
                        PelisServidores.NOMBRE_VIDSRC,
                        PelisServidores.NOMBRE_VIMEUS,
                        PelisServidores.NOMBRE_VSEMBED_EN),
                Arrays.asList(s.opciones.keySet().toArray(new String[0])));
        assertEquals("https://vimeus.com/e/movie?tmdb=550&view_key=abc123",
                s.opciones.get(PelisServidores.NOMBRE_VIMEUS));
        // vsembed sin ds_lang=es se avisa como inglés, como ya hacía la ficha.
        assertEquals("Inglés", s.idiomas.get(PelisServidores.NOMBRE_VSEMBED_EN));
        assertEquals("Español", s.idiomas.get(PelisServidores.NOMBRE_VIMEUS));
    }

    @Test
    public void fusionarDeduplicaPorUrlYNombreYSaltaLoInvalido() {
        PelisServidores.Servidores s =
                PelisServidores.servidoresDe(peli("tt0133093"), null, null);
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put("alt", "https://vimeus.com/e/movie?tmdb=550&view_key=abc123");
        m.put("alt9", "https://vimeus.com/e/movie?tmdb=550&view_key=abc123"); // misma URL
        m.put("alt8", "");                                                     // vacía
        m.put("alt7", "ftp://no-es-web");                                      // no http
        m.put("alt6", "https://nuevo.net/e?a=1&amp;b=2");
        PelisServidores.fusionar(s, m);
        assertEquals(4, s.opciones.size());
        assertTrue(s.opciones.values().contains("https://nuevo.net/e?a=1&b=2"));
        assertEquals("https://nuevo.net/e?a=1&b=2", s.opciones.get("Servidor alt6"));
        // Nulos no rompen nada.
        PelisServidores.fusionar(s, null);
        PelisServidores.fusionar(null, m);
        assertEquals(4, s.opciones.size());
    }

    @Test
    public void nombresVisiblesSegunElHost() {
        assertEquals(PelisServidores.NOMBRE_VIMEUS,
                PelisServidores.nombreVisibleDeEmbed("alt", "https://vimeus.com/e/movie?tmdb=1"));
        assertEquals(PelisServidores.NOMBRE_VIMEUS,
                PelisServidores.nombreVisibleDeEmbed("alt", "https://vimeos.net/embed-1.html"));
        assertEquals(PelisServidores.NOMBRE_EMBED69,
                PelisServidores.nombreVisibleDeEmbed("alt1", "https://embed69.org/f/tt1/"));
        assertEquals(PelisServidores.NOMBRE_VSEMBED_ES,
                PelisServidores.nombreVisibleDeEmbed("alt3", "https://vsembed.ru/vs_src.php?type=movie&ds_lang=es"));
        assertEquals(PelisServidores.NOMBRE_VSEMBED_EN,
                PelisServidores.nombreVisibleDeEmbed("alt3", "https://vsembed.ru/vs_src.php?type=movie"));
        assertEquals(PelisServidores.NOMBRE_PLAYPASTE,
                PelisServidores.nombreVisibleDeEmbed("playpaste", "https://playpaste.link/player/embed.php?id=t"));
        assertEquals("Servidor alt9",
                PelisServidores.nombreVisibleDeEmbed("alt9", "https://otro.net/e/1"));
        assertEquals("Servidor alt9",
                PelisServidores.nombreVisibleDeEmbed("alt9", null));
        assertEquals("Servidor",
                PelisServidores.nombreVisibleDeEmbed("", "https://otro.net/e/1"));
    }

    @Test
    public void idiomaSegunLaUrl() {
        assertEquals("Español", PelisServidores.idiomaDeUrl("https://vidsrc.sh/embed/movie?imdb=tt1&ds_lang=es"));
        assertEquals("Inglés", PelisServidores.idiomaDeUrl("https://x.net/e?ds_lang=en"));
        assertEquals("Inglés", PelisServidores.idiomaDeUrl("https://vsembed.ru/vs_src.php?type=movie"));
        assertEquals("Español", PelisServidores.idiomaDeUrl("https://vimeus.com/e/movie?tmdb=1"));
        assertEquals("Español", PelisServidores.idiomaDeUrl(null));
    }

    // ----------------------------------------------------- NavegadorExterno

    @Test
    public void textoDelMenuSegunHayaBrave() {
        assertEquals("Abrir en Brave", NavegadorExterno.textoAbrirEn("com.brave.browser"));
        assertEquals("Abrir en Brave", NavegadorExterno.textoAbrirEn("com.brave.browser_beta"));
        assertEquals("Abrir en el navegador", NavegadorExterno.textoAbrirEn(null));
    }

    @Test
    public void paquetesDeBraveQueSeBuscan() {
        assertEquals(2, NavegadorExterno.PAQUETES_BRAVE.length);
        assertEquals("com.brave.browser", NavegadorExterno.PAQUETES_BRAVE[0]);
        assertEquals("com.brave.browser_beta", NavegadorExterno.PAQUETES_BRAVE[1]);
    }

    @Test
    public void sinContextoONiUrlNoSeAbreNada() {
        assertFalse(NavegadorExterno.abrir(null, "https://embed69.org/f/tt1/"));
        assertFalse(NavegadorExterno.abrir(null, null));
        assertFalse(NavegadorExterno.abrir(null, "  "));
    }

    // ---------------------------------------------------- contratos de fuente

    private static String fuente(String archivo) {
        String r = "dza/fut/paipo/" + archivo;
        try (InputStream in = CuatroServidoresYBraveTest.class.getClassLoader()
                .getResourceAsStream(r)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ignore) { }
        for (String base : new String[]{"src/main/java/", "app/src/main/java/"}) {
            File f = new File(base + r);
            if (f.isFile()) {
                try {
                    return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                } catch (java.io.IOException e) {
                    throw new AssertionError("no pude leer " + f + ": " + e);
                }
            }
        }
        throw new AssertionError("no encuentro la fuente de " + archivo);
    }

    private static String manifest() {
        for (String p : new String[]{"src/main/AndroidManifest.xml",
                "app/src/main/AndroidManifest.xml"}) {
            File f = new File(p);
            if (f.isFile()) {
                try {
                    return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                } catch (java.io.IOException e) {
                    throw new AssertionError("no pude leer " + p + ": " + e);
                }
            }
        }
        throw new AssertionError("no encuentro AndroidManifest.xml");
    }

    @Test
    public void laFichaConsultaAlSitioFusionaYOfreceBrave() {
        String detalle = fuente("PelisDetailActivity.java");
        assertTrue("consulta los embeds del sitio",
                detalle.contains("M3u8PelisResolver.resolverServidores(idBuscado, seBuscado, epBuscado)"));
        assertTrue("fusiona sin duplicar",
                detalle.contains("PelisServidores.fusionar(fusionados, fusionables)"));
        assertTrue("abre el embed en el navegador externo",
                detalle.contains("NavegadorExterno.abrir(this, url)"));
        assertTrue("el texto depende de si Brave está instalado",
                detalle.contains("NavegadorExterno.textoAbrirEn(paqueteBrave)"));
        assertTrue("el diálogo ofrece reproducir dentro de la app",
                detalle.contains("\"Reproducir en la app\""));
        // Contratos anteriores del arreglo del resolver: no se tocan.
        assertTrue(detalle.contains("resolverConLimite(url, 35_000)"));
        assertFalse(detalle.contains("25_000"));
    }

    @Test
    public void elManifestDeclaraLaVisibilidadDeBrave() {
        // Android 11+ filtra paquetes: sin <queries>, detectar Brave
        // instalado puede dar falso negativo.
        String mani = manifest();
        assertTrue(mani.contains("<queries>"));
        assertTrue(mani.contains("com.brave.browser"));
        assertTrue(mani.contains("com.brave.browser_beta"));
    }

    @Test
    public void elResolverDelSitioExponeLosEmbeds() {
        String resolver = fuente("M3u8PelisResolver.java");
        assertTrue(resolver.contains("public static LinkedHashMap<String, String> resolverServidores(String id, String se, String ep)"));
        assertTrue(resolver.contains("static LinkedHashMap<String, String> extraerEmbedsDelJson(String json)"));
    }
}
