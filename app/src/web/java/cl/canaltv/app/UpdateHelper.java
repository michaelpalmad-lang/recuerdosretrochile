package cl.canaltv.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * SOLO VERSIÓN GITHUB/DOWNLOADER (sabor "web").
 * Actualizaciones dentro de la app: revisa si hay una versión nueva en GitHub,
 * avisa a la interfaz, descarga el APK con progreso y abre el instalador de
 * Android directamente (sin pasar por el navegador).
 */
final class UpdateHelper {

    /** Avisos que muestra la interfaz (player.html). */
    interface Ui {
        void hay(int version, String notas, boolean ofrecer);
        void progreso(int pct);
        void fallo();
        void permiso();
        void instalando();
        void sinNovedad();
        void errorRevision();
        void avisoTienda(String titulo, String texto);
    }

    private static final String API =
            "https://api.github.com/repos/michaelpalmad-lang/recuerdosretrochile/releases/latest";
    private static final String APK =
            "https://github.com/michaelpalmad-lang/recuerdosretrochile/releases/latest/download/recuerdosretro.apk";
    /** Aviso "Ya estamos en Google Play": se activa editando aviso-play.json en GitHub. */
    private static final String AVISO =
            "https://raw.githubusercontent.com/michaelpalmad-lang/recuerdosretrochile/main/aviso-play.json";
    private static final String PAQUETE_PLAY = "cl.recuerdosretro.tv";
    private String paqueteTienda = PAQUETE_PLAY;
    /** versionCode = 100 + número de compilación de GitHub (ver app/build.gradle). */
    static final int BASE = 100;

    private final Activity act;
    private final Ui ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private File apkDescargado;
    private boolean esperandoPermiso = false;
    private boolean ofrecidoAlAbrir = false;
    private volatile boolean descargando = false;
    private volatile boolean cancelado = false;

    UpdateHelper(Activity act, Ui ui) {
        this.act = act;
        this.ui = ui;
    }

    /** "1.12" según la versión instalada. */
    String versionInstalada() {
        int n = numeroInstalado();
        return n > 0 ? "1." + n : "";
    }

    /**
     * Revisa en segundo plano. Automático (manual=false): ofrece una vez por apertura.
     * Manual: siempre responde (hay versión nueva, ya está al día o no se pudo revisar).
     */
    void revisar(boolean manual) {
        if (!manual && ofrecidoAlAbrir) return;
        new Thread(() -> {
            try {
                int instalada = numeroInstalado();
                JSONObject rel = new JSONObject(leer(API));
                int nueva = numeroDeTag(rel.optString("tag_name", ""));
                String notas = rel.optString("body", "").trim();
                if (notas.length() > 400) notas = "";
                final String n = notas;
                final boolean hayNueva = nueva > instalada && instalada > 0;
                main.post(() -> {
                    if (act.isFinishing()) return;
                    if (hayNueva) {
                        ofrecidoAlAbrir = true;
                        ui.hay(nueva, n, true);
                    } else if (manual) {
                        ui.sinNovedad();
                    }
                });
                // Si no hay versión nueva, revisa el aviso de Google Play (solo al abrir)
                if (!hayNueva && !manual) revisarAvisoTienda();
            } catch (Exception e) {
                if (manual) main.post(ui::errorRevision);
            }
        }).start();
    }

    /** Lee aviso-play.json; si "activo" es true y la persona no lo descartó, se muestra. */
    private void revisarAvisoTienda() {
        try {
            if (act.getSharedPreferences("aviso", 0).getBoolean("descartado", false)) return;
            JSONObject a = new JSONObject(leer(AVISO));
            if (!a.optBoolean("activo", false)) return;
            paqueteTienda = a.optString("paquete", PAQUETE_PLAY);
            final String titulo = a.optString("titulo", "Ya estamos en Google Play");
            final String texto = a.optString("texto",
                    "Instala la versión oficial desde la tienda. Después puedes desinstalar esta.");
            main.post(() -> { if (!act.isFinishing()) ui.avisoTienda(titulo, texto); });
        } catch (Exception ignored) { }
    }

    void abrirTienda() {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + paqueteTienda)));
        } catch (Exception e) {
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + paqueteTienda)));
            } catch (Exception ignored) { }
        }
    }

    void descartarAvisoTienda() {
        act.getSharedPreferences("aviso", 0).edit().putBoolean("descartado", true).apply();
    }

    /** Llamar desde onResume: si fue a activar el permiso, continúa la instalación. */
    void alVolver() {
        if (!esperandoPermiso || apkDescargado == null) return;
        esperandoPermiso = false;
        instalar(apkDescargado);
    }

    void cancelar() {
        cancelado = true;
    }

    void abrirPermiso() {
        esperandoPermiso = true;
        try {
            act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + act.getPackageName())));
        } catch (Exception e) {
            esperandoPermiso = false;
        }
    }

    void descargar() {
        if (descargando) return;
        descargando = true;
        cancelado = false;
        ui.progreso(0);
        new Thread(() -> {
            File destino = new File(act.getCacheDir(), "actualizacion/recuerdosretro.apk");
            try {
                destino.getParentFile().mkdirs();
                HttpURLConnection c = abrir(APK);
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(destino)) {
                    byte[] buf = new byte[16384];
                    long leido = 0;
                    int n, ultimo = -1;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelado) throw new InterruptedException("cancelado");
                        out.write(buf, 0, n);
                        leido += n;
                        if (total > 0) {
                            int pct = (int) (leido * 100 / total);
                            if (pct != ultimo) {
                                ultimo = pct;
                                main.post(() -> ui.progreso(pct));
                            }
                        }
                    }
                }
                descargando = false;
                main.post(() -> {
                    apkDescargado = destino;
                    ui.progreso(100);
                    instalar(destino);
                });
            } catch (InterruptedException e) {
                descargando = false;
            } catch (Exception e) {
                descargando = false;
                if (!cancelado) main.post(ui::fallo);
            }
        }).start();
    }

    private void instalar(File apk) {
        // Android 8+: la app necesita permiso para instalar actualizaciones
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            ui.permiso();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".archivos", apk);
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            ui.instalando();
        } catch (Exception e) {
            ui.fallo();
        }
    }

    // ------------------------------------------------------------------

    private int numeroInstalado() {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return (int) code - BASE;
        } catch (Exception e) {
            return -1;
        }
    }

    /** "v1.12" → 12 */
    private static int numeroDeTag(String tag) {
        try {
            return Integer.parseInt(tag.substring(tag.lastIndexOf('.') + 1).replaceAll("\\D", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    private static HttpURLConnection abrir(String url) throws Exception {
        // sigue redirecciones de GitHub manualmente
        for (int i = 0; i < 5; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "RecuerdosRetroApp");
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                url = c.getHeaderField("Location");
                c.disconnect();
                continue;
            }
            if (code != 200) throw new Exception("HTTP " + code);
            return c;
        }
        throw new Exception("Demasiadas redirecciones");
    }

    private static String leer(String url) throws Exception {
        HttpURLConnection c = abrir(url);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) sb.append(l);
        }
        return sb.toString();
    }
}
