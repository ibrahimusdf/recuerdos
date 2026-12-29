package dza.fut.paipo;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/**
 * Apertura de páginas en un navegador externo, con preferencia por Brave.
 *
 * Brave existe en dos paquetes en Android: el normal
 * ({@code com.brave.browser}) y el beta ({@code com.brave.browser_beta}).
 * Si ninguno está instalado se deja que el sistema presente su selector
 * habitual de navegadores posibles (Chrome, el predeterminado…). Nunca se
 * abre una URL inventada: solo los embeds reales que trae el catálogo o
 * que devuelve el sitio.
 */
public final class NavegadorExterno {

    public static final String[] PAQUETES_BRAVE = {
            "com.brave.browser",
            "com.brave.browser_beta",
    };

    private NavegadorExterno() {
    }

    /** Paquete de Brave instalado, o {@code null} si no lo está. */
    public static String paqueteBrave(Context ctx) {
        if (ctx == null) return null;
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        for (String paquete : PAQUETES_BRAVE) {
            try {
                if (pm.getPackageInfo(paquete, 0) != null) return paquete;
            } catch (android.content.pm.PackageManager.NameNotFoundException ignorado) {
                // seguir con el siguiente candidato
            }
        }
        return null;
    }

    /** ¿Corre Brave en este teléfono? (para el texto del menú) */
    public static boolean hayBrave(Context ctx) {
        return paqueteBrave(ctx) != null;
    }

    /** Intent ACTION_VIEW para la URL, fijado a Brave si está instalado. */
    public static Intent intentPara(Context ctx, String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String brave = paqueteBrave(ctx);
        if (brave != null) intent.setPackage(brave);
        return intent;
    }

    /**
     * Abre {@code url} en Brave (si está) o en el navegador predeterminado
     * a través del selector del sistema. Devuelve {@code false} si no hay
     * ningún navegador capaz de abrirla.
     */
    public static boolean abrir(Context ctx, String url) {
        if (ctx == null || url == null || url.trim().isEmpty()) return false;
        try {
            ctx.startActivity(intentPara(ctx, url));
            return true;
        } catch (android.content.ActivityNotFoundException sinNavegador) {
            // Brave fijado pero falló al abrir: reintentar sin fijar paquete.
            try {
                Intent libre = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                libre.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(libre);
                return true;
            } catch (RuntimeException tampoco) {
                return false;
            }
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Texto del menú según haya Brave o no. Puro (sin Context) para poder
     *  probarlo en JVM: recibe el paquete detectado o null. */
    public static String textoAbrirEn(String paqueteBrave) {
        return paqueteBrave != null ? "Abrir en Brave" : "Abrir en el navegador";
    }
}
