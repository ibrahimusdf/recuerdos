package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v7.39.15 — lo que pidió el usuario: «que funcione bien y más rápido posible» y
 * «recuperar todos los canales» (no encontraba National Geographic Wild).
 *
 * <p>Los datos de los números están medidos hoy contra el backend real: la semilla
 * empaquetada trae 15 299 canales y 12 con «Nat Geo»; el alcance {@code latam} trae
 * 2 500 y 0.</p>
 */
public class RapidoYTodosLosCanalesTest {

    private static Canal canal(String titulo) {
        Canal c = new Canal();
        c.title = titulo;
        Canal.OpcionCanal o = new Canal.OpcionCanal();
        o.url = "dramalive://play?id_live=" + titulo.replace(' ', '_');
        c.options = new ArrayList<>(Arrays.asList(o));
        return c;
    }

    private static List<String> titulos(List<Canal> l) {
        List<String> t = new ArrayList<>();
        for (Canal c : l) t.add(c.title);
        return t;
    }

    // ── «recuperar todos los canales»: la semilla ya no se tira ──

    @Test public void laSemillaNoSePierdeCuandoHayCatalogoRemoto() {
        List<Canal> remoto = new ArrayList<>(Arrays.asList(
                canal("MBC Iraq"), canal("beIN Sports 1")));
        List<Canal> semilla = new ArrayList<>(Arrays.asList(
                canal("National Geographic Wild (Bulgaria)"),
                canal("MBC Iraq"),                              // repetido: no se duplica
                canal("Nat Geo People (576i)")));

        List<Canal> juntos = FusionRejilla.sinPerderNinguno(remoto, semilla, null);

        // lo del remoto va primero y en su orden
        assertEquals("MBC Iraq", juntos.get(0).title);
        assertEquals("beIN Sports 1", juntos.get(1).title);
        // y lo que SOLO estaba en la semilla no desaparece
        assertTrue(titulos(juntos).contains("National Geographic Wild (Bulgaria)"));
        assertTrue(titulos(juntos).contains("Nat Geo People (576i)"));
        // sin duplicar
        int veces = 0;
        for (Canal c : juntos) if (c.title.equals("MBC Iraq")) veces++;
        assertEquals(1, veces);
    }

    @Test public void sinRemotoLaSemillaSaleEntera() {
        List<Canal> semilla = new ArrayList<>(Arrays.asList(
                canal("National Geographic Wild (Bulgaria)"), canal("National Geographic Wild (Russia)")));
        List<Canal> juntos = FusionRejilla.sinPerderNinguno(null, semilla, null);
        assertEquals(2, juntos.size());
    }

    @Test public void laBaseRellenaSinDuplicar() {
        List<Canal> remoto = new ArrayList<>(Arrays.asList(canal("A1")));
        List<Canal> semilla = new ArrayList<>(Arrays.asList(canal("B1")));
        List<Canal> base = new ArrayList<>(Arrays.asList(canal("A1"), canal("C1")));
        List<Canal> juntos = FusionRejilla.sinPerderNinguno(remoto, semilla, base);
        assertEquals(Arrays.asList("A1", "B1", "C1"), titulos(juntos));
    }

    // ── los canales que el usuario decía que existían ──

    @Test public void lasDiezVariantesDeNatGeoWildSobrevivenALaFusion() {
        List<Canal> remoto = new ArrayList<>(Arrays.asList(canal("Documentary")));   // latam
        List<Canal> semilla = new ArrayList<>();
        String[] variantes = {"Bulgaria", "Czech Republic", "Hungary", "India", "Poland",
                "Romania", "Russia", "Turkiye", "Ukraine", "United States"};
        for (String v : variantes) semilla.add(canal("National Geographic Wild (" + v + ")"));

        List<Canal> juntos = FusionRejilla.sinPerderNinguno(remoto, semilla, null);

        int natgeoWild = 0;
        for (Canal c : juntos) if (c.title.startsWith("National Geographic Wild")) natgeoWild++;
        assertEquals("las 10 variantes tienen que llegar a la rejilla", 10, natgeoWild);
    }

    // ── «más rápido»: la caché de opciones ──

    @Test public void loGuardadoValeDiezMinutos() {
        long ahora = 1_000_000_000L;
        assertTrue(new ApiDrama.Guardado(ahora - 1000, "{}").vigente(ahora));
        assertTrue(new ApiDrama.Guardado(ahora - ApiDrama.VIGENCIA_MS, "{}").vigente(ahora));
        assertFalse(new ApiDrama.Guardado(ahora - ApiDrama.VIGENCIA_MS - 1, "{}").vigente(ahora));
    }

    @Test public void sinContextoLaCacheNoRompeNada() {
        // el camino de disco nunca lanza: es una optimización, no un deber
        assertNull(ApiDrama.loGuardado(null, "232425", "live_tv_aljeria1"));
        ApiDrama.guardar(null, "232425", "live_tv_aljeria1", "{}");
    }

    @Test public void laVigenciaEsMasCortaQueElEnfriamientoDeFallo() {
        // 10 min de datos buenos frente a 60 s de castigo: no se pisan
        assertTrue(ApiDrama.VIGENCIA_MS > ApiDrama.ENFRIAMIENTO_MS);
        assertTrue("y sigue siendo «reciente», no eterno", ApiDrama.VIGENCIA_MS <= 30 * 60 * 1000L);
    }

    // ── la familia de canales: Nat Geo Wild caído → su hermana ──

    @Test public void laFamiliaQuitaElPaisYElIdioma() {
        assertEquals("national geographic wild",
                PlayerActivity.familiaDelCanal("National Geographic Wild (Bulgaria)"));
        assertEquals("national geographic wild",
                PlayerActivity.familiaDelCanal("National Geographic Wild (United States) HD East"));
        assertEquals("national geographic",
                PlayerActivity.familiaDelCanal("National Geographic | ناشيونال جيوغرافيك"));
        assertEquals("bein sports 1", PlayerActivity.familiaDelCanal("beIN Sports 1 (1080p)"));
    }

    @Test public void unNombreDeUnaPalabraNoTieneFamilia() {
        // no se emparejan canales sueltos: «ESPN» no es familia de «ESPN2»
        assertEquals("", PlayerActivity.familiaDelCanal("ESPN"));
        assertEquals("", PlayerActivity.familiaDelCanal(null));
        assertEquals("", PlayerActivity.familiaDelCanal(""));
    }

    @Test public void dosVariantesDelMismoCanalSonLaMismaFamilia() {
        String a = PlayerActivity.familiaDelCanal("National Geographic Wild (Russia)");
        String b = PlayerActivity.familiaDelCanal("National Geographic Wild (Poland) (576i)");
        assertEquals(a, b);
        assertNotNull(a);
    }
}
