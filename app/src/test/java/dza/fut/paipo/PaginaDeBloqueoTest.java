package dza.fut.paipo;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * v7.39.8 — «la leña blanca»: la página de bloqueo de Cloudflare dentro del WebView.
 *
 * <p><b>De dónde sale el texto.</b> Captura del usuario al abrir «Bein S. 2»
 * (2026-11-18 00:47:36 UTC): el marco enseñaba, en vez del vídeo,</p>
 *
 * <pre>
 *   Error HTTP 403
 *   Ray ID: {{.RayID}}
 *   2026-11-18 00:47:36 UTC
 *   Website Access Blocked
 *   ... blocked due to Terms of Service violations
 * </pre>
 *
 * <p>El cuerpo de esa página es casi blanco, de ahí el nombre. Mientras está puesta, el
 * vigilante de los 15 s cree que el embed «aún no arrancó» y le da 15 s más: 30 s de
 * blanco antes de pasar al siguiente servidor (y por eso «después funciona normal»).</p>
 */
public class PaginaDeBloqueoTest {

    /** El texto tal cual se ve en la captura. */
    private static final String CLOUDFLARE_403 =
            "Error HTTP 403\n"
            + "Ray ID: {{.RayID}}\n"
            + "2026-11-18 00:47:36 UTC\n"
            + "Website Access Blocked\n"
            + "This website is using a security service to protect itself from online "
            + "attacks. The action you just performed triggered the security solution.\n"
            + "blocked due to Terms of Service violations";

    @Test
    public void laPaginaDeLaCapturaSeReconoce() {
        assertTrue(PlayerActivity.esPaginaDeBloqueo(CLOUDFLARE_403));
    }

    @Test
    public void laPlantillaSinRenderizarTampocoSeEscapa() {
        // Si se ve el RayID sin sustituir, es la respuesta de error y no el reproductor.
        assertTrue(PlayerActivity.esPaginaDeBloqueo("Ray ID: {{.RayID}}"));
    }

    @Test
    public void enEspanolTambien() {
        assertTrue(PlayerActivity.esPaginaDeBloqueo("Acceso bloqueado\nRay ID: 8a2b"));
        assertTrue(PlayerActivity.esPaginaDeBloqueo("sitio bloqueado por el propietario"));
    }

    @Test
    public void unReproductorNormalNoSeConfunde() {
        // Lo que de verdad devuelve un embed que funciona: ni de lejos.
        assertFalse(PlayerActivity.esPaginaDeBloqueo(
                "<html><body><video src=\"https://cdn/x.m3u8\"></video></body></html>"));
        assertFalse(PlayerActivity.esPaginaDeBloqueo(
                "Reproductor\nCargando canal...\nbeIN Sports 2"));
        assertFalse(PlayerActivity.esPaginaDeBloqueo(""));
        assertFalse(PlayerActivity.esPaginaDeBloqueo(null));
    }

    @Test
    public void siLaApiDijo403EseEmbedNoSePinta() {
        // v7.39.11 — EL CASO DEL LOGCAT. beIN 1 traía:
        //   · [3] embed http=403 emite=false -> https://ordernap.net/e/z7iiiknxnuqjk
        // y la app lo pintaba igual: 30 s de página de Cloudflare.
        DramaResolucion.Opcion muerta = DramaResolucion.deApi(
                "https://ordernap.net/e/z7iiiknxnuqjk", DramaResolucion.Tipo.EMBEBIDA,
                null, null, 3, 403, Boolean.FALSE);
        assertTrue("un embed con 403 de la API no se pinta", PlayerActivity.laApiLoDescarto(muerta));

        DramaResolucion.Opcion sinEmitir = DramaResolucion.deApi(
                "https://quotarevival.net/e/x", DramaResolucion.Tipo.EMBEBIDA,
                null, null, 6, 200, Boolean.FALSE);
        assertTrue("«emite:false» también se descarta", PlayerActivity.laApiLoDescarto(sinEmitir));
    }

    @Test
    public void unaDirectaSePruebaAunqueLaApiDude() {
        // Las directas (el proxy /p/…) se prueban SIEMPRE: la API se equivoca con ellas
        // (es el caso que arregló la v7.38.9).
        DramaResolucion.Opcion directa = DramaResolucion.deApi(
                "https://api/p/1/2/0.m3u8", DramaResolucion.Tipo.DIRECTA,
                null, null, 0, 403, Boolean.FALSE);
        assertFalse("una directa nunca se descarta por la API", PlayerActivity.laApiLoDescarto(directa));
        // Y una opción sin datos de la API tampoco se descarta.
        DramaResolucion.Opcion sinDatos = DramaResolucion.deApi(
                "https://ordernap.net/e/ok", DramaResolucion.Tipo.EMBEBIDA, null, null, 1);
        assertFalse(PlayerActivity.laApiLoDescarto(sinDatos));
    }

    @Test
    public void un403DeAnuncioNoCuentaPeroElDelEmbedSi() {
        // El embed va en un iframe: NO es «main frame». Mi filtro anterior tiraba esos.
        assertTrue(PlayerActivity.esBloqueoHttp(403, true));
        // Lo que sí hay que descartar es publicidad y estáticos.
        assertTrue(PlayerActivity.esSubrecursoDeAnuncio("https://doubleclick.net/x"));
        assertTrue(PlayerActivity.esSubrecursoDeAnuncio("https://adsco.re/banner.png"));
        assertFalse(PlayerActivity.esSubrecursoDeAnuncio("https://ordernap.net/e/z7iiiknxnuqjk"));
        assertTrue(PlayerActivity.esSubrecursoEstatico("https://cdn/x/logo.png?x=1"));
        assertFalse(PlayerActivity.esSubrecursoEstatico("https://ordernap.net/e/abc"));
    }

    @Test
    public void losCodigosQueCuentanComoBloqueo() {
        // v7.39.10 — la señal que de verdad llega cuando el bloqueo está DENTRO del
        // iframe (otro dominio: el padre no puede leer su texto). Solo la petición
        // principal cuenta; un 403 de un anuncio no puede tumbar el vídeo.
        assertTrue(PlayerActivity.esBloqueoHttp(403, true));
        assertTrue(PlayerActivity.esBloqueoHttp(401, true));
        assertTrue(PlayerActivity.esBloqueoHttp(451, true));
        assertFalse("un 403 de un anuncio no es el canal", PlayerActivity.esBloqueoHttp(403, false));
        assertFalse("un 404 es un servidor roto, no un bloqueo", PlayerActivity.esBloqueoHttp(404, true));
        assertFalse("un 200 no es un bloqueo", PlayerActivity.esBloqueoHttp(200, true));
    }

    @Test
    public void unaPaginaQueSoloMencionaCloudflareNoEsUnBloqueo() {
        // Un pie de página con «cloudflare» no puede tumbar el embed.
        assertFalse(PlayerActivity.esPaginaDeBloqueo(
                "<footer>Protected by Cloudflare</footer><video></video>"));
    }
}
