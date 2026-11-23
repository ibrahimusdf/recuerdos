package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v7.39.12 — los seis puntos del pedido 71, medidos en seco.
 *
 * <p>Los datos que los motivan son del logcat del usuario (Argelia 1): la API tardó
 * ~12,5 s, la carrera cerró sin ganadora a los ~15 s, una fuente directa repetía
 * {@code ConnectException} y otra moría con {@code UnknownHost}.</p>
 */
public class Carrera73912Test {

    // ── punto 3: el tope de conexión es corto, el de lectura no ──────────────

    @Test public void elTopeDeConexionEsCortoYElDeLecturaLargo() {
        // 6 s para conectar: un host que no conecta en 6 s no va a conectar.
        assertEquals(6000, CarreraDeOpciones.TOPE_CONEXION_MS);
        // y la lectura sigue teniendo su margen, que no se toca en este pedido.
        assertEquals(15000, CarreraDeOpciones.TOPE_MS);
        assertEquals(22000, CarreraDeOpciones.TOPE_PROXY_MS);
        assertTrue(CarreraDeOpciones.TOPE_CONEXION_MS < CarreraDeOpciones.TOPE_MS);
    }

    // ── punto 3: qué es «no conecté» y qué no ────────────────────────────────

    @Test public void sinConexionEsLoQueNoLlegoAHablarConElServidor() {
        assertTrue(CarreraDeOpciones.esFalloDeConexion(new ConnectException("refused")));
        assertTrue(CarreraDeOpciones.esFalloDeConexion(new UnknownHostException("ghost.host")));
        assertTrue(CarreraDeOpciones.esFalloDeConexion(new NoRouteToHostException("no route")));
        assertTrue(CarreraDeOpciones.esFalloDeConexion(
                new SocketTimeoutException("connect timed out")));
    }

    @Test public void unTimeoutDeLecturaNoEsUnFalloDeConexion() {
        // «Read timed out» es un servidor que SÍ está y va lento: merece su reintento.
        assertFalse(CarreraDeOpciones.esFalloDeConexion(
                new SocketTimeoutException("Read timed out")));
        assertFalse(CarreraDeOpciones.esFalloDeConexion(new java.io.IOException("reset by peer")));
        assertFalse(CarreraDeOpciones.esFalloDeConexion(null));
    }

    @Test public void elFalloDeConexionSeVeAunqueVengaEnvuelto() {
        Throwable envuelto = new java.io.IOException("causa",
                new ConnectException("refused"));
        assertTrue(CarreraDeOpciones.esFalloDeConexion(envuelto));
    }

    // ── punto 3 + 5: una sonda que no conecta queda enterrada ────────────────

    @Test public void unaSondaSinConexionEsMuerteRotundaYNoSeReintenta() {
        DramaResolucion.Opcion op =
                DramaResolucion.directaCon("http://135.125.109.73:9000/x.m3u8", null, null);
        assertTrue(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 0, false, "sin conexion", 6100)));
        assertTrue(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 0, false, "timeout", 15000)));
        assertTrue(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 0, false, "UnknownHostException", 1)));
        assertTrue(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 403, false, "no rotundo", 175)));
        // pero un 200 que no es manifiesto NO es muerte: puede ser otra cosa.
        assertFalse(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 200, false, "no es manifiesto", 900)));
    }

    // ── punto 2: lo que llega tarde entra en la carrera en marcha ────────────

    @Test public void loTardioEntraSiNoSeHabiaLanzado() {
        Set<String> lanzadas = new LinkedHashSet<>();
        lanzadas.add("http://a/x.m3u8");
        List<DramaResolucion.Opcion> cola = java.util.Collections.synchronizedList(
                new ArrayList<>(Arrays.asList(
                        DramaResolucion.directaCon("http://a/x.m3u8", null, null),   // repetida
                        DramaResolucion.directaCon("http://b/y.m3u8", null, null),
                        DramaResolucion.directaCon("http://c/z.m3u8", null, null))));

        List<DramaResolucion.Opcion> nuevas = CarreraDeOpciones.recoger(cola, lanzadas);

        assertEquals(2, nuevas.size());
        assertEquals("http://b/y.m3u8", nuevas.get(0).url);
        assertEquals("http://c/z.m3u8", nuevas.get(1).url);
        assertTrue("la cola se vacía al recogerla", cola.isEmpty());
        assertEquals("y se recuerda lo lanzado", 3, lanzadas.size());
    }

    @Test public void loTardioNoSePruebaDosVecesSiLlegaRepetido() {
        Set<String> lanzadas = new LinkedHashSet<>();
        List<DramaResolucion.Opcion> cola = java.util.Collections.synchronizedList(
                new ArrayList<DramaResolucion.Opcion>());
        cola.add(DramaResolucion.directaCon("http://b/y.m3u8", null, null));
        assertEquals(1, CarreraDeOpciones.recoger(cola, lanzadas).size());

        cola.add(DramaResolucion.directaCon("http://b/y.m3u8", null, null));
        assertEquals(0, CarreraDeOpciones.recoger(cola, lanzadas).size());
    }

    @Test public void recogerSinColaNoRompeNada() {
        assertNotNull(CarreraDeOpciones.recoger(null, new LinkedHashSet<String>()));
        assertTrue(CarreraDeOpciones.recoger(null, new LinkedHashSet<String>()).isEmpty());
    }

    @Test public void loTardioRespetaElFiltroDeCandidatas() {
        // Un embed no entra a la carrera ni llegando tarde (v7.39.4 sigue en pie).
        Set<String> lanzadas = new LinkedHashSet<>();
        List<DramaResolucion.Opcion> cola = java.util.Collections.synchronizedList(
                new ArrayList<>(Arrays.asList(
                        DramaResolucion.directaCon("https://ordernap.net/e/b11wbtzmon53m", null, null),
                        DramaResolucion.directaCon("http://bueno/0.m3u8", null, null))));
        List<DramaResolucion.Opcion> nuevas = CarreraDeOpciones.recoger(cola, lanzadas);
        assertEquals(1, nuevas.size());
        assertEquals("http://bueno/0.m3u8", nuevas.get(0).url);
    }

    // ── punto 4: cortar las perdedoras de verdad ────────────────────────────

    @Test public void cortarTodasDesconectaCadaConexionSinLanzar() throws Exception {
        List<java.net.HttpURLConnection> vivas =
                java.util.Collections.synchronizedList(new ArrayList<java.net.HttpURLConnection>());
        final int[] cortadas = new int[1];
        for (int i = 0; i < 3; i++) {
            vivas.add(new java.net.HttpURLConnection(new java.net.URL("http://x/" + i)) {
                @Override public void connect() { }
                @Override public void disconnect() { cortadas[0]++; }
                @Override public boolean usingProxy() { return false; }
            });
        }
        CarreraDeOpciones.cortarTodas(vivas);
        assertEquals("las tres se desconectan", 3, cortadas[0]);
    }

    @Test public void cortarTodasAguantaUnaListaVaciaONula() {
        CarreraDeOpciones.cortarTodas(null);
        CarreraDeOpciones.cortarTodas(new ArrayList<java.net.HttpURLConnection>());
    }

    // ── punto 5: el fallo caduca, el éxito no ───────────────────────────────

    @Test public void unFalloViejoCaducaYLaFuenteVuelveASuTurno() {
        long ahora = 1_000_000_000L;
        ServidoresDelCanal.Conocido reciente =
                new ServidoresDelCanal.Conocido("http://a/x.m3u8", null, null, 0, 3, ahora - 1000);
        ServidoresDelCanal.Conocido viejo =
                new ServidoresDelCanal.Conocido("http://b/y.m3u8", null, null, 0, 3,
                        ahora - ServidoresDelCanal.CADUCA_EL_FALLO_MS - 1);
        ServidoresDelCanal.Conocido bueno =
                new ServidoresDelCanal.Conocido("http://c/z.m3u8", null, null, 2, 0, ahora);

        assertFalse(ServidoresDelCanal.falloCaducado(reciente, ahora));
        assertTrue(ServidoresDelCanal.falloCaducado(viejo, ahora));
        assertFalse("sin fallos no hay nada que caducar",
                ServidoresDelCanal.falloCaducado(bueno, ahora));
        assertFalse(ServidoresDelCanal.falloCaducado(null, ahora));
    }

    @Test public void elRecuerdoDeUnExitoNoCaduca() {
        long ahora = 1_000_000_000L;
        ServidoresDelCanal.Conocido sano = new ServidoresDelCanal.Conocido(
                "http://c/z.m3u8", "UA", "ref", 5, 0, ahora - 30L * 24 * 3600 * 1000);
        // 30 días después sigue contando como bueno: lo que caduca es el fallo, no el éxito.
        assertFalse(ServidoresDelCanal.falloCaducado(sano, ahora));
        assertTrue(sano.esFiable());
    }

    // ── punto 1: una sola coordinación, una sola entrega ────────────────────

    private static String fuenteDePlayer() throws Exception {
        File f = new File("src/main/java/dza/fut/paipo/PlayerActivity.java");
        if (!f.exists()) f = new File("app/src/main/java/dza/fut/paipo/PlayerActivity.java");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test public void laDirectaDeGlasbiEntraALaCarreraYNoAlReproductor() throws Exception {
        String src = fuenteDePlayer();
        int glbr = src.indexOf("log(\"glbr resuelto -> \" + rr[0]);");
        assertTrue("existe el camino del glbr", glbr > 0);
        // el trozo que va del «glbr resuelto» hasta el final de su bloque de UI
        int fin = src.indexOf("});", src.indexOf("lanzarCarrera(", glbr));
        assertTrue(fin > glbr);
        String tramo = src.substring(glbr, fin);

        assertTrue("la directa se presenta como candidata",
                tramo.contains("DramaResolucion.directaCon(")
                        && tramo.contains("rr[0], null, streamReferer"));
        assertTrue("y entra a la carrera", tramo.contains("lanzarCarrera("));
        assertFalse("pero NO se entrega a la vez al reproductor por el camino directo: "
                        + "eso era la doble entrega del pedido 71",
                tramo.contains("resolverStreamDirecto("));
    }

    @Test public void unaSolaCoordinacionDecideQuienEntrega() throws Exception {
        String src = fuenteDePlayer();
        // el único sitio que pone una fuente ganadora en el reproductor es aplicarGanadora
        int a = src.indexOf("private void aplicarGanadoraYa(");
        assertTrue(a > 0);
        String cuerpo = src.substring(a, src.indexOf("\n    }", a));
        assertTrue("la ganadora va al reproductor por probarServidor",
                cuerpo.contains("probarServidor(r.opcion)"));
    }

    // ── punto 2: lo tardío no se encola detrás de la carrera ────────────────

    @Test public void loTardioSeSumaALaCarreraEnMarcha() throws Exception {
        String src = fuenteDePlayer();
        assertTrue("hay una cola para lo que llega tarde",
                src.contains("colaParaLaCarrera"));
        assertTrue("y la carrera la recoge mientras corre",
                src.contains("CarreraDeOpciones.correrConAmpliacion("));
        assertTrue("si la anterior murió sin ganadora, lo tardío se prueba igual",
                src.contains("probarLoQueLlegoTarde("));
        assertTrue("y al cambiar de canal la cola no se arrastra",
                src.contains("colaParaLaCarrera.clear();"));
    }

    // ── punto 5: se recuerda lo confirmado, y solo eso ──────────────────────

    @Test public void sinImagenNoSeRecuerdaNingunaFuente() throws Exception {
        String src = fuenteDePlayer();
        int a = src.indexOf("private void recordarServidorQueFunciona(");
        assertTrue(a > 0);
        String cuerpo = src.substring(a, src.indexOf("mainHandler.postDelayed", a));
        assertTrue("sin READY se sale sin apuntar",
                cuerpo.contains("if (!streamReady)"));
        assertFalse("la excepción de la proxada (v7.39.5) se retira: guardaba por intento, "
                        + "no por confirmación",
                cuerpo.contains("esLaProxada"));
        assertFalse(cuerpo.contains("ServidoresDelCanal.apuntarExito")
                && cuerpo.indexOf("ServidoresDelCanal.apuntarExito") < cuerpo.indexOf("if (!streamReady)"));
    }

    // ── punto 4 (segunda mitad): lo enterrado no se reintenta en el reproductor ──

    @Test public void loQueLaCarreraEnterroSeCortaEnElReproductor() throws Exception {
        String src = fuenteDePlayer();
        assertTrue("existe el corte de la fuente enterrada",
                src.contains("private void cortarLoQueSeEnterro("));
        assertTrue("la carrera apunta qué url está arrancando",
                src.contains("urlDeLaFuente = urlEnReproduccion;"));
        assertTrue("y al cerrar la carrera se comprueba",
                src.contains("cortarLoQueSeEnterro(miGeneracion);"));
        // el método corta de verdad: sin reintentos y sin seguir "en marcha"
        int a = src.indexOf("private void cortarLoQueSeEnterro(");
        String cuerpo = src.substring(a, src.indexOf("\n    }", a));
        assertTrue("usa el descarte de la carrera",
                cuerpo.contains("descartesDeLaCarrera.estaMuerta(enMarcha)"));
        assertTrue("apaga el arranque", cuerpo.contains("fuenteNativaEnMarcha = false;"));
        assertTrue("y no deja reintentos",
                cuerpo.contains("errorRefreshCount = MAX_REFRESH_RETRIES;"));
    }

    @Test public void elFalloDeConexionDelReproductorTambienEsMuerte() {
        // el error que el logcat repite 8 veces en aljeria1
        DramaResolucion.Opcion op = DramaResolucion.directaCon(
                "http://149.62.177.98:8000/play/a00i/index.m3u8", null, null);
        java.net.SocketTimeoutException t = new java.net.SocketTimeoutException(
                "failed to connect to /149.62.177.98 (port 8000) from /192.168.1.43 (port 45228) after 8000ms");
        assertTrue(CarreraDeOpciones.esFalloDeConexion(t));
        assertTrue(PlayerActivity.esMuerteRotunda(
                new CarreraDeOpciones.Respuesta(op, 0, false, "sin conexion", 8000)));
    }

    // ── v7.39.14: el enfriamiento no puede robarle a un canal su consulta ──

    @Test public void unCanalNuevoPreguntaALaApiAunqueVengaDeUnEnfriamiento() throws Exception {
        java.io.File f = new java.io.File("src/main/java/dza/fut/paipo/ApiDrama.java");
        if (!f.exists()) f = new java.io.File("app/src/main/java/dza/fut/paipo/ApiDrama.java");
        String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        int a = src.indexOf("static Opciones pedirOpciones(");
        assertTrue(a > 0);
        String cuerpo = src.substring(a, src.indexOf("try {", a));
        assertTrue("se pregunta igual durante el enfriamiento",
                cuerpo.contains("if (sesionSinApi())"));
        assertTrue("y se sale del enfriamiento para que el tope sea el de despertar",
                cuerpo.contains("estado = SIN_PROBAR;"));
        // Una instalación antigua tampoco debe volver a usar un host de Render.
        assertNull(ApiDrama.basePermitida("https://dramalive-api-08th.onrender.com"));
    }

    // ── punto 6: las cuatro etapas ─────────────────────────────────────────

    @Test public void lasCuatroEtapasSeMiden() throws Exception {
        String src = fuenteDePlayer();
        assertTrue("1) respuesta del resolver", src.contains("resolver canal (2 POST)"));
        assertTrue("2) ganadora de la carrera", src.contains("\"ganadora de la carrera\""));
        assertTrue("3) primer HTTP de reproducción",
                src.contains("primer HTTP de reproducción"));
        assertTrue("4) Ready", src.contains("primer fotograma (ExoPlayer)"));
    }
}
