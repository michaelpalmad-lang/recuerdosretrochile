package cl.canaltv.app;

import android.app.Activity;

/**
 * VERSIÓN GOOGLE PLAY (sabor "play").
 * Google Play actualiza la app por su cuenta: aquí no hay actualizador interno
 * ni descargas de APK. Esta clase solo mantiene la misma forma que la de la
 * versión GitHub para compartir el resto del código.
 */
final class UpdateHelper {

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

    UpdateHelper(Activity act, Ui ui) { }

    String versionInstalada() { return BuildConfig.VERSION_NAME; }

    void revisar(boolean manual) { }
    void alVolver() { }
    void cancelar() { }
    void abrirPermiso() { }
    void descargar() { }
    void abrirTienda() { }
    void descartarAvisoTienda() { }
}
