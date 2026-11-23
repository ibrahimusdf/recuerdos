package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v7.39.6 — los canales de belkafut tienen que LLEGAR a la rejilla siempre.
 *
 * <p><b>El fallo que cubre.</b> {@code AutoCanales.recorrer} se para en la primera
 * fuente que responde, y la primera de la cadena es el catálogo remoto, que solo trae
 * canales de Drama ({@code dramalive://}). Así que {@code data_unificado.json} —los
 * canales que NO son de Drama: HBO, Cartoon Network, CNN, BBC, ESPN…— solo se leía si
 * TODAS las demás fallaban. En la práctica, sus canales externos no aparecían nunca.
 *
 * <p>Prueba la parte que decide: {@link AutoCanales#conBelkafut} y la detección de
 * canales con URL directa.
 */
public class BelkafutEnLaRejillaTest {

    private static Canal canal(String titulo, String url, String categoria) {
        Canal c = new Canal();
        c.title = titulo;
        c.category = categoria;
        Canal.OpcionCanal o = new Canal.OpcionCanal();
        o.url = url;
        c.options = new ArrayList<>(Arrays.asList(o));
        return c;
    }

    /** Lo que trae el catálogo remoto: solo Drama. */
    private static List<Canal> drama() {
        return new ArrayList<>(Arrays.asList(
                canal("Bein S. 1", "dramalive://play?id_live=live_tv_bein1&u=1", "Sports"),
                canal("MBC Iraq", "dramalive://play?id_live=live_tv_mbc&u=1", "Most watched")));
    }

    /** Lo que trae belkafut: Drama + externos. */
    private static List<Canal> belkafut() {
        return new ArrayList<>(Arrays.asList(
                canal("Bein S. 1", "dramalive://play?id_live=live_tv_bein1&u=1", "Sports"),
                canal("HBO Signature", "http://45.228.234.30:16000/play/a05t/index.m3u8", "Movies"),
                canal("Cartoon Network", "http://190.14.10.19:16000/play/a09d/index.m3u8", "Kids"),
                canal("CNN Español", "https://embed.saohgdasregions.fun/embed.php?id=cnn", "News")));
    }

    @Test
    public void losCanalesExternosSeSumanALosDeDrama() {
        List<Canal> juntos = AutoCanales.conBelkafut(drama(), belkafut());
        assertEquals("los 2 de Drama + los 3 externos", 5, juntos.size());
        assertTrue("HBO tiene que estar", contieneTitulo(juntos, "HBO Signature"));
        assertTrue("Cartoon Network tiene que estar", contieneTitulo(juntos, "Cartoon Network"));
        assertTrue("CNN tiene que estar", contieneTitulo(juntos, "CNN Español"));
    }

    @Test
    public void dramaVaDelanteYNoSeDuplica() {
        List<Canal> juntos = AutoCanales.conBelkafut(drama(), belkafut());
        assertEquals("Bein S. 1", juntos.get(0).title);
        assertEquals("MBC Iraq", juntos.get(1).title);
        // "Bein S. 1" viene en las dos listas y no puede salir dos veces.
        assertEquals(1, cuantasVeces(juntos, "Bein S. 1"));
    }

    @Test
    public void elOrdenDeDramaNoSeToca() {
        List<Canal> soloDrama = drama();
        List<Canal> juntos = AutoCanales.conBelkafut(soloDrama, belkafut());
        assertEquals(soloDrama.get(0).title, juntos.get(0).title);
        assertEquals(soloDrama.get(1).title, juntos.get(1).title);
    }

    @Test
    public void sinBelkafutLaListaSeQuedaComoEstaba() {
        List<Canal> juntos = AutoCanales.conBelkafut(drama(), new ArrayList<>());
        assertEquals(2, juntos.size());
        assertFalse(contieneTitulo(juntos, "HBO Signature"));
    }

    @Test
    public void belkafutCaidoNoRompeNada() {
        List<Canal> juntos = AutoCanales.conBelkafut(drama(), new ArrayList<Canal>());
        assertEquals(2, juntos.size());
    }

    @Test
    public void laFuenteBelkafutSeReconoceParaNoPedirlaDosVeces() {
        // La del respaldo en GitHub: entre "belkafut" y "data_unificado.json" está
        // refs/heads/main/, que es lo que rompía la comprobación.
        AutoCanales.Fuente si = new AutoCanales.Fuente("Belkafut",
                "https://raw.githubusercontent.com/belkaperu/belkafut/refs/heads/main/data_unificado.json",
                false);
        assertTrue(si.esBelkafut());
        AutoCanales.Fuente no = new AutoCanales.Fuente("Belkafut", AutoCanales.UNIFICADO, false);
        assertFalse(no.esBelkafut());
    }

    private static boolean contieneTitulo(List<Canal> canales, String titulo) {
        for (Canal c : canales) if (titulo.equals(c.title)) return true;
        return false;
    }

    private static int cuantasVeces(List<Canal> canales, String titulo) {
        int n = 0;
        for (Canal c : canales) if (titulo.equals(c.title)) n++;
        return n;
    }
}
