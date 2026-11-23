package dza.fut.paipo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.List;
import java.util.Map;

/**
 * v7.39.15 — pruebas SIN red del resolvedor que ahora vive en la app.
 *
 * <p>La parte de red (glasbi/glbr) se validó aparte con el mismo alambre desde Java:
 * {@code glasbi → .LS. → glbr → https://…/index.html → #EXTM3U (HTTP 200)}. Aquí se
 * fija el parseo y lo que se le entrega a ExoPlayer: el UA y el Referer del proveedor
 * tienen que llegar enteros a la opción, porque sin ellos el CDN da 403.</p>
 */
public class ApiDramaLocalTest {

    private static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36";

    @Test
    public void elSobreLlevaElFgCodeYElServidorQueExigeElProveedor() {
        JsonObject extra = new JsonObject();
        extra.addProperty("id", "live_tv_beinsport1");
        JsonObject p = ApiDramaLocal.payload("232425", extra);
        assertEquals("232425", p.get("KEY_ACTIVATED_TYPE").getAsString());
        assertEquals("live_tv_beinsport1", p.get("id").getAsString());
        assertEquals(ApiDramaLocal.MAIN_SERVER, p.get("mainServer").getAsString());
        assertEquals("web_241", p.get("version_name").getAsString());
        assertTrue(p.get("isStoreVersion").getAsBoolean());
        assertTrue(p.get("appCount").getAsString().contains("runCount"));
        // Sin fg: el de siempre, nunca un sobre vacío.
        assertEquals(ApiDramaLocal.CODIGO_POR_DEFECTO,
                ApiDramaLocal.payload(null, null).get("KEY_ACTIVATED_TYPE").getAsString());
    }

    @Test
    public void troceaUrlBackupYJsonConSufijo() {
        String json = "{\"url\":\"https://ordernap.net/e/abc\",\"agent\":\"" + UA + "\","
                + "\"headers\":{\"User-Agent\":\"" + UA + "\",\"Referer\":\"https://ordernap.net/\"}}"
                + " -- double_redirect";
        JsonObject live = new JsonObject();
        live.addProperty("id_live", "live_tv_beinsport1");
        live.addProperty("url", "http://.LS.V2live_tv_custom_handler_live_tv_beinsport1_description_SD_/s");
        live.addProperty("backup", "http://.LS.V2live_tv_custom_handler_live_tv_beinsport1_description_HD_/s"
                + " -- redirect -;- " + json + " -;- "
                + "https://sup7.superdatanet.cfd/hd/azmyqsojuqbm/index.html -- " + UA);

        List<ApiDramaLocal.Cruda> ops = ApiDramaLocal.trocear(live);
        assertEquals(4, ops.size());
        assertEquals("marcador", ops.get(0).tipo);
        assertEquals("marcador", ops.get(1).tipo);
        assertEquals("redirect", ops.get(1).agente);
        assertEquals("embed", ops.get(2).tipo);
        assertEquals("https://ordernap.net/e/abc", ops.get(2).url);
        assertEquals("https://ordernap.net/", ops.get(2).cabeceras.get("Referer"));
        assertEquals("pagina", ops.get(3).tipo);
        assertEquals(UA, ops.get(3).agente);

        assertTrue("un live vacío no debe inventar opciones",
                ApiDramaLocal.trocear(new JsonObject()).isEmpty());
    }

    @Test
    public void clasificaLosMarcadoresYLosEmbedsPorSuForma() {
        assertEquals("marcador",
                ApiDramaLocal.tipoDe("http://.LS.V2live_tv_custom_handler_live_tv_beinsport1_description_HD_/s"));
        assertEquals("marcador",
                ApiDramaLocal.tipoDe(".LS.V2redirectV2_livekora_48b5e3fa84e97a798ee717b0e26da298_1_serv:GeneralCrawler;"));
        assertEquals("embed", ApiDramaLocal.tipoDe("https://ordernap.net/e/z7iiiknxnuqjk"));
        assertEquals("directa", ApiDramaLocal.tipoDe("https://host/pages/abc/index.m3u8"));
        assertEquals("pagina", ApiDramaLocal.tipoDe("https://max6.maxcontentdataios.shop/pages/hpofmctnrzdl/index.html"));
        assertEquals("otra", ApiDramaLocal.tipoDe(null));
    }

    @Test
    public void lasCabecerasDelGlbrMandanYElAgentSirveDeRespaldo() {
        JsonObject info = (JsonObject) JsonParser.parseString("{"
                + "\"url\":\"https://max6.maxcontentdataios.shop/pages/x/index.html\","
                + "\"agent\":\"" + UA + "\",\"mediatype\":\"hls\","
                + "\"headers\":{\"User-Agent\":\"" + UA + "\","
                + "\"Referer\":\"https://max6.maxcontentdataios.shop/\"}}");
        Map<String, String> h = ApiDramaLocal.cabecerasDe(info);
        assertEquals(UA, h.get("User-Agent"));
        assertEquals("https://max6.maxcontentdataios.shop/", h.get("Referer"));

        JsonObject sinCabeceras = new JsonObject();
        sinCabeceras.addProperty("agent", UA);
        assertEquals(UA, ApiDramaLocal.cabecerasDe(sinCabeceras).get("User-Agent"));
        assertTrue(ApiDramaLocal.cabecerasDe(null).isEmpty());
    }

    @Test
    public void laOpcionEntregadaConservaUaRefererYLoQueLaSondaMidio() {
        ApiDramaLocal.Fila f = new ApiDramaLocal.Fila(
                1, ".LS.V2…", "directa");
        f.url = "https://sup7.superdatanet.cfd/hd/azmyqsojuqbm/index.html";
        f.ua = UA;
        f.referer = "https://sup7.superdatanet.cfd/";
        f.http = 200;
        f.emite = true;
        f.hls = true;
        f.ms = 1234;

        List<DramaResolucion.Opcion> out = ApiDramaLocal.aOpciones(
                java.util.Collections.singletonList(f));
        assertEquals(1, out.size());
        DramaResolucion.Opcion o = out.get(0);
        assertEquals(f.url, o.url);
        assertEquals(DramaResolucion.Tipo.DIRECTA, o.tipo);
        assertEquals(UA, o.ua);
        assertEquals(f.referer, o.referer);
        assertEquals(200, o.http);
        assertEquals(Boolean.TRUE, o.emite);
        assertTrue("host de la cadena: ExoPlayer directo, sin WebView",
                DramaResolucion.abreEnExoPlayerDirecto(o.url));
    }

    @Test
    public void noSeCuelanPortalesNiUrlsSinResolvers() {
        ApiDramaLocal.Fila portal = new ApiDramaLocal.Fila(0, "youtube", "otra");
        portal.url = "https://www.youtube.com/@beINSPORTS/live";
        portal.emite = true;
        ApiDramaLocal.Fila sinUrl = new ApiDramaLocal.Fila(1, "marcador", "marcador");
        sinUrl.url = "";
        ApiDramaLocal.Fila embed = new ApiDramaLocal.Fila(2, "ordernap", "embed");
        embed.url = "https://ordernap.net/e/abc";
        embed.http = 403;
        embed.emite = false;

        List<DramaResolucion.Opcion> out = ApiDramaLocal.aOpciones(
                java.util.Arrays.asList(portal, sinUrl, embed));
        assertEquals(1, out.size());
        assertEquals(DramaResolucion.Tipo.EMBEBIDA, out.get(0).tipo);
        assertEquals(403, out.get(0).http);
        assertEquals(Boolean.FALSE, out.get(0).emite);
        assertTrue(ApiDramaLocal.aOpciones(null).isEmpty());
        assertFalse(new ApiDramaLocal.Fila(9, "x", "marcador").emite);
        assertNotNull(ApiDramaLocal.CODIGO_POR_DEFECTO);
    }
}
