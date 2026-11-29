package cl.canaltv.app;

import android.view.Gravity;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;
import androidx.mediarouter.app.MediaRouteButton;

import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaMetadata;
import com.google.android.gms.cast.framework.CastButtonFactory;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.CastState;
import com.google.android.gms.cast.framework.CastStateListener;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;


/**
 * Chromecast (solo celular): la interfaz muestra el botón "Ver en TV" y la
 * pantalla "Transmitiendo en…"; aquí se maneja la conexión y se envía la señal.
 */
final class CastHelper {

    interface Listener {
        void onCastAvailable(boolean hay);
        void onCastStart(String tv);
        void onCastEnd();
    }

    private final AppCompatActivity act;
    private final FrameLayout root;
    private final Listener listener;

    private CastContext ctx;
    /** Botón nativo invisible: abre el selector de TV de Google. */
    private MediaRouteButton boton;

    /** Enlace oficial HLS del canal (panel tvstream.cl). */
    static final String ENLACE_OFICIAL = "https://panel.tvstream.cl:1936/8034/8034/playlist.m3u8";

    private String enlace = ENLACE_OFICIAL;
    private CastSession sesion;
    private boolean cargadoEnTV = false;
    private int estado = CastState.NO_DEVICES_AVAILABLE;

    CastHelper(AppCompatActivity act, FrameLayout root, Listener listener) {
        this.act = act;
        this.root = root;
        this.listener = listener;
    }

    /** Devuelve false si el teléfono no tiene servicios de Google / Cast. */
    boolean iniciar() {
        try {
            ctx = CastContext.getSharedInstance(act);
        } catch (Exception e) {
            ctx = null;
            return false;
        }
        boton = new MediaRouteButton(act);
        CastButtonFactory.setUpMediaRouteButton(act.getApplicationContext(), boton);
        boton.setAlpha(0f);
        boton.setFocusable(false);
        boton.setClickable(false);
        root.addView(boton, new FrameLayout.LayoutParams(1, 1, Gravity.TOP | Gravity.START));

        ctx.addCastStateListener(estadoListener);
        ctx.getSessionManager().addSessionManagerListener(sesionListener, CastSession.class);
        estado = ctx.getCastState();
        avisarDisponible();

        // Si ya había una transmisión activa (app reabierta)
        CastSession actual = ctx.getSessionManager().getCurrentCastSession();
        if (actual != null && actual.isConnected()) empezar(actual);
        return true;
    }

    void liberar() {
        if (ctx == null) return;
        ctx.removeCastStateListener(estadoListener);
        ctx.getSessionManager().removeSessionManagerListener(sesionListener, CastSession.class);
    }

    boolean transmitiendo() {
        return sesion != null;
    }

    /** Abre el selector de televisores de Google (botón "Ver en TV"). */
    void abrirSelector() {
        if (boton != null) boton.performClick();
    }

    /** Botón "Detener transmisión". */
    void detener() {
        try { ctx.getSessionManager().endCurrentSession(true); } catch (Exception ignored) { }
    }

    /** Lo llama la app cada vez que el reproductor pide un enlace .m3u8. */
    void enlaceDetectado(String url) {
        if (url == null) return;
        boolean mejor = enlace == null
                || (enlace.contains("chunklist") && !url.contains("chunklist"));
        if (!mejor) return;
        enlace = url;
        if (sesion != null && !cargadoEnTV) cargarEnTV();
    }

    // ------------------------------------------------------------------

    private final CastStateListener estadoListener = new CastStateListener() {
        @Override
        public void onCastStateChanged(int nuevo) {
            estado = nuevo;
            avisarDisponible();
        }
    };

    private final SessionManagerListener<CastSession> sesionListener = new SessionManagerListener<CastSession>() {
        @Override public void onSessionStarted(CastSession s, String id) { empezar(s); }
        @Override public void onSessionResumed(CastSession s, boolean b) { empezar(s); }
        @Override public void onSessionEnded(CastSession s, int error) { terminar(); }
        @Override public void onSessionStartFailed(CastSession s, int error) { terminar(); }
        @Override public void onSessionResumeFailed(CastSession s, int error) { terminar(); }
        @Override public void onSessionSuspended(CastSession s, int reason) { }
        @Override public void onSessionStarting(CastSession s) { }
        @Override public void onSessionEnding(CastSession s) { }
        @Override public void onSessionResuming(CastSession s, String id) { }
    };

    private void avisarDisponible() {
        listener.onCastAvailable(estado != CastState.NO_DEVICES_AVAILABLE);
    }

    private void empezar(CastSession s) {
        boolean nueva = sesion == null;
        sesion = s;
        cargadoEnTV = false;
        String tv = "tu TV";
        try { if (s.getCastDevice() != null) tv = s.getCastDevice().getFriendlyName(); } catch (Exception ignored) { }
        if (nueva) listener.onCastStart(tv);

        // Si el TV ya está mostrando algo de esta sesión, no se recarga
        RemoteMediaClient rmc = s.getRemoteMediaClient();
        if (rmc != null && rmc.getMediaInfo() != null) { cargadoEnTV = true; return; }
        cargarEnTV();
    }

    private void terminar() {
        if (sesion == null) return;
        sesion = null;
        cargadoEnTV = false;
        listener.onCastEnd();
    }

    private void cargarEnTV() {
        if (sesion == null || enlace == null) return;
        RemoteMediaClient rmc = sesion.getRemoteMediaClient();
        if (rmc == null) return;

        MediaMetadata md = new MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE);
        md.putString(MediaMetadata.KEY_TITLE, act.getString(R.string.app_name));
        md.putString(MediaMetadata.KEY_SUBTITLE, "En vivo · 70's 80's 90's");

        MediaInfo info = new MediaInfo.Builder(enlace)
                .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
                .setContentType("application/x-mpegURL")
                .setMetadata(md)
                .build();
        rmc.load(new MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).build());
        cargadoEnTV = true;
    }
}
