package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v7.39.7 — las tres cosas que el usuario marcó como fallos de la 7.39.6:
 *
 * <ol>
 *   <li>YouTube no puede salir como servidor (gastaba 30 s del plan B sin emitir);</li>
 *   <li>las opciones que da la API tienen que estar en la fila de servidores, no solo
 *       en el plan B;</li>
 *   <li>los chips se llaman «1», «2», «3»…, no «Servidor 1/2».</li>
 * </ol>
 */
public class ServidoresDeLaApiYPortalesTest {

    private static DramaResolucion.Opcion op(String url, DramaResolucion.Tipo tipo) {
        return new DramaResolucion.Opcion(url, tipo, null, null, "", false);
    }

    // ───────────── 1. YouTube fuera ─────────────

    @Test
    public void youtubeNoEsUnServidor() {
        // Medido en el logcat del usuario (2026-11-19 14:51:10): beIN Sports tenía
        // «· EMBEBIDA → https://www.youtube.com/@beINSPORTS/live» y se quedaba 30 s
        // con el marco cargado antes de pasar al siguiente.
        assertTrue(DramaResolucion.esPaginaDePortal("https://www.youtube.com/@beINSPORTS/live"));
        assertTrue(DramaResolucion.esPaginaDePortal("https://youtu.be/abc"));
        assertFalse(DramaResolucion.esPaginaDePortal("http://135.125.109.73:9000/beinsport4_.m3u8"));
        assertFalse(DramaResolucion.esPaginaDePortal("https://shd-gcp-live.edgenextcdn.net/x/index.mpd"));
    }

    @Test
    public void laListaDelUsuarioNoTraePortales() {
        List<DramaResolucion.Opcion> todas = new ArrayList<>(Arrays.asList(
                op("http://135.125.109.73:9000/beinsport4_.m3u8", DramaResolucion.Tipo.DIRECTA),
                op("https://www.youtube.com/@beINSPORTS/live", DramaResolucion.Tipo.EMBEBIDA),
                op("https://ordernap.net/e/b11wbtzmon53m", DramaResolucion.Tipo.EMBEBIDA)));
        List<DramaResolucion.Opcion> sin = DramaResolucion.sinPortales(todas);
        assertEquals("YouTube se va, los otros dos se quedan", 2, sin.size());
        for (DramaResolucion.Opcion o : sin) {
            assertFalse("no puede quedar YouTube: " + o.url, o.url.contains("youtube"));
        }
    }

    @Test
    public void utilesTampocoDejaPasarUnPortal() {
        // `utiles()` es lo que alimenta el plan B: si dejaba pasar el portal, el plan B
        // gastaba un turno entero en él.
        String backup = "https://www.youtube.com/@beINSPORTS/live -- embed"
                + " -;- http://135.125.109.73:9000/beinsport4_.m3u8 -- redirect";
        List<DramaResolucion.Opcion> utiles = DramaResolucion.utiles(null, backup);
        for (DramaResolucion.Opcion o : utiles) {
            assertFalse("portal en utiles(): " + o.url, o.url.contains("youtube"));
        }
    }

    // ───────────── 2. las de la API están en la lista ─────────────

    @Test
    public void lasOpcionesDeLaApiVanEnLaListaDelCanal() {
        // Lo que la API devuelve para beIN 1: la proxada /p/…/0.m3u8 responde 200.
        String proxada = "https://api.dramalive.site/p/codigo/live_tv_beinsport1/0.m3u8";
        List<DramaResolucion.Opcion> deLaApi = new ArrayList<>(Arrays.asList(
                op(proxada, DramaResolucion.Tipo.DIRECTA)));
        List<DramaResolucion.Opcion> delCanal = DramaResolucion.utiles(
                "marcador.LS.V2", "backup -- redirect");
        List<DramaResolucion.Opcion> plan =
                DramaResolucion.planDeAtaque(null, deLaApi, delCanal);
        boolean esta = false;
        for (DramaResolucion.Opcion o : plan) if (proxada.equals(o.url)) esta = true;
        assertTrue("la proxada de la API tiene que estar en el plan del canal", esta);
    }

    // ───────────── 3. los chips son 1, 2, 3 ─────────────

    @Test
    public void losChipsSeLlamanUnoDosTres() {
        assertEquals("1", PlayerActivity.etiquetaDeServidor(0, 6, null));
        assertEquals("3", PlayerActivity.etiquetaDeServidor(2, 6, ""));
        assertEquals("6", PlayerActivity.etiquetaDeServidor(5, 6, "Servidor 6"));
        // Un solo servidor: «Ver» (como siempre).
        assertEquals("Ver", PlayerActivity.etiquetaDeServidor(0, 1, null));
        assertEquals("Ver", PlayerActivity.etiquetaDeServidor(0, 1, "Ver"));
    }

    @Test
    public void laCalidadSeConservaPorqueEsCortaYUtil() {
        assertEquals("720p", PlayerActivity.etiquetaDeServidor(2, 4, "720p"));
        assertEquals("HD", PlayerActivity.etiquetaDeServidor(0, 3, "HD"));
        // Pero una etiqueta larga se numera: no cabe en la fila.
        assertEquals("1", PlayerActivity.etiquetaDeServidor(0, 3, "EMBEBIDA DLW"));
        assertEquals("2", PlayerActivity.etiquetaDeServidor(1, 3, "description_M+_"));
    }

    @Test
    public void delApiNiOtraNiNombresInternos() {
        // v7.39.9 — el logcat del usuario enseñaba chips «DL» y «OTRA»: son etiquetas
        // internas (el marcador .LS. y «otra» del plan B), no calidades.
        for (String basura : new String[]{"DL", "OTRA", "DLW", "EMBEBIDA", "description_M+_",
                "M+", "LB", "Servidor 2", "Ver", "", null}) {
            String et = PlayerActivity.etiquetaDeServidor(3, 6, basura);
            assertEquals("no se numera: «" + basura + "»", "4", et);
        }
    }

    @Test
    public void lasCalidadesDeVerdadSiSeQuedan() {
        for (String cal : new String[]{"720p", "1080p", "480P", "4K", "SD", "HD", "FHD", "HD+"}) {
            assertEquals("se pierde la calidad " + cal, cal,
                    PlayerActivity.etiquetaDeServidor(0, 5, cal));
        }
    }

    @Test
    public void nuncaSaleServidorUno() {
        for (int i = 0; i < 12; i++) {
            String et = PlayerActivity.etiquetaDeServidor(i, 12, "Servidor " + (i + 1));
            assertFalse("salió largo: " + et, et.toLowerCase().contains("servidor"));
        }
    }
}
