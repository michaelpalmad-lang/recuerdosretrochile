package cl.canaltv.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.app.UiModeManager;
import android.graphics.drawable.Icon;
import android.os.PowerManager;
import android.util.Rational;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayOutputStream;
import org.json.JSONObject;
import java.io.InputStream;
import java.util.ArrayList;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

public class MainActivity extends AppCompatActivity implements CastHelper.Listener, UpdateHelper.Ui {

    public static final String EXTRA_SALIR = "salir";

    // Dominio base del reproductor: las rutas relativas del script se resuelven contra él
    private static final String BASE_URL = "https://panel.tvstream.cl:2020/";
    /** Política de privacidad (Google exige un enlace dentro de la app). */
    static final String PRIVACIDAD_URL = "https://recuerdosretro.com/privacidad-tv/";

    /** Página de la política, abierta dentro de la app (en el TV no suele haber navegador). */
    private WebView privacidad;
    /** Márgenes de barras del sistema y muesca, en px CSS, para la interfaz. */
    private String insetsJs = "RR.setInsets(0,0,0,0)";

    private FrameLayout root;
    private WebView web;
    private WebView intro;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean esTV;
    private boolean cargado = false;
    private boolean pausado = false;
    private boolean servicioIniciado = false;
    private boolean enPip = false;
    private boolean detenido = false;
    private UpdateHelper actualizador;
    private CastHelper cast;       // Chromecast (solo celular)
    private boolean transmitiendo = false;

    /** Recibe Pausar/Reanudar y Cerrar desde la notificación y la pantalla de bloqueo. */
    private final BroadcastReceiver controles = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (PlaybackService.ACCION_TOGGLE.equals(i.getAction())) setPausado(!pausado);
            else if (PlaybackService.ACCION_CERRAR.equals(i.getAction())) finish();
        }
    };

    /** WebView que en el celular nunca se entera de que la app pasó a segundo plano. */
    static final class FondoWebView extends WebView {
        boolean mantenerVisible = false;
        FondoWebView(Context c) { super(c); }
        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(mantenerVisible ? View.VISIBLE : visibility);
        }
    }

    /** Hace creer al reproductor que la página siempre está visible (no se pausa al minimizar). */
    private static final String VISIBLE_JS =
        "(function(){function kv(doc){try{var w=doc.defaultView;if(!w||w.__kv)return;w.__kv=true;" +
        " var d=function(n,v){try{Object.defineProperty(doc,n,{get:function(){return v},configurable:true});}catch(e){}};" +
        " d('hidden',false);d('webkitHidden',false);d('visibilityState','visible');d('webkitVisibilityState','visible');" +
        " ['visibilitychange','webkitvisibilitychange','pagehide','freeze','blur'].forEach(function(n){" +
        "  w.addEventListener(n,function(e){if(e.target===w||e.target===doc){e.stopImmediatePropagation();}},true);});" +
        " }catch(e){}} window.__kvApply=kv; kv(document);})();";

    /** true cuando la interfaz tiene controles o un aviso abiertos (Atrás los cierra). */
    private boolean uiAbierta = false;
    private long ultimoAtras = 0;
    private boolean castDisponible = false;
    private String castTv = null;
    private int updVersion = -1;
    private String updNotas = "";

    /** Ejecuta JavaScript de la interfaz (player.html). */
    private void js(String code) {
        if (web != null) web.evaluateJavascript("window.RR&&(" + code + ")", null);
    }

    private static String q(String t) {
        return JSONObject.quote(t == null ? "" : t);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent().getBooleanExtra(EXTRA_SALIR, false)) { finish(); return; }

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        esTV = detectarTV();

        // Android 15+: la app se dibuja bajo las barras; la interfaz recibe los márgenes
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets i = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            float d = getResources().getDisplayMetrics().density;
            insetsJs = "RR.setInsets(" + Math.round(i.top / d) + "," + Math.round(i.right / d) + ","
                    + Math.round(i.bottom / d) + "," + Math.round(i.left / d) + ")";
            js(insetsJs);
            return WindowInsetsCompat.CONSUMED;
        });
        // Atrás (gesto, botón o control remoto): compatible con Android 16
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { atras(); }
        });
        FondoWebView fw = new FondoWebView(this);
        fw.mantenerVisible = !esTV;
        web = fw;
        web.setBackgroundColor(Color.BLACK);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        actualizador = new UpdateHelper(this, this);
        configureWebView();
        if (!esTV) {
            cast = new CastHelper(this, root, this);
            if (!cast.iniciar()) cast = null;
        }
        mostrarIntro();
        // Revisa actualizaciones cuando termina la intro
        handler.postDelayed(() -> { if (!enPip && !isFinishing()) actualizador.revisar(false); }, 6000);
        hideSystemUi();

        if (!esTV) {
            // Celular: permiso de notificación (Android 13+) y servicio para sonar en segundo plano
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
            IntentFilter f = new IntentFilter();
            f.addAction(PlaybackService.ACCION_TOGGLE);
            f.addAction(PlaybackService.ACCION_CERRAR);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(controles, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(controles, f);
            actualizarServicio();
            actualizarPip();
        }
    }

    private void setPausado(boolean p) {
        pausado = p;
        js("RR.setPaused(" + p + ")");
        actualizarServicio();
        actualizarPip();
    }

    // ---------- Chromecast ----------

    @Override
    public void onCastAvailable(boolean hay) {
        castDisponible = hay;
        js("RR.setCastAvailable(" + hay + ")");
    }

    @Override
    public void onCastStart(String tv) {
        transmitiendo = true;
        castTv = tv;
        js("RR.setCasting(true," + q(tv) + ")");
        setPausado(true);          // el teléfono se silencia; suena el TV
        detenerServicio();         // la notificación la maneja Chromecast
        servicioIniciado = false;
        actualizarPip();
    }

    @Override
    public void onCastEnd() {
        transmitiendo = false;
        castTv = null;
        js("RR.setCasting(false,'')");
        setPausado(false);         // vuelve a sonar en el teléfono
        actualizarPip();
    }

    // ---------- Ventana flotante (Picture-in-Picture), solo celular ----------

    private boolean pipDisponible() {
        return !esTV && Build.VERSION.SDK_INT >= 26
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    @SuppressLint("NewApi")
    private PictureInPictureParams parametrosPip() {
        int f = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent piToggle = PendingIntent.getBroadcast(this, 10,
                new Intent(PlaybackService.ACCION_TOGGLE).setPackage(getPackageName()), f);
        ArrayList<RemoteAction> acciones = new ArrayList<>();
        acciones.add(new RemoteAction(
                Icon.createWithResource(this, pausado ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause),
                pausado ? "Reanudar" : "Pausar", pausado ? "Reanudar" : "Pausar", piToggle));
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 9))
                .setActions(acciones);
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(!transmitiendo).setSeamlessResizeEnabled(false);
        return b.build();
    }

    /** Actualiza el botón Pausa/Reanudar de la ventana flotante y el auto-ingreso (Android 12+). */
    @SuppressLint("NewApi")
    private void actualizarPip() {
        if (!pipDisponible()) return;
        try { setPictureInPictureParams(parametrosPip()); } catch (Exception ignored) { }
    }

    /** Entra a la ventana flotante. Devuelve false si no se pudo (equipo sin soporte o permiso apagado). */
    @SuppressLint("NewApi")
    private boolean entrarPip() {
        if (!pipDisponible() || transmitiendo) return false;
        if (enPip) return true;
        try { return enterPictureInPictureMode(parametrosPip()); } catch (Exception e) { return false; }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Inicio / cambiar de app: en Android 12+ entra solo; en 8–11 lo pedimos aquí
        if (Build.VERSION.SDK_INT < 31) entrarPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPip, newConfig);
        enPip = isInPip;
        if (isInPip && intro != null) {
            WebView v = intro; intro = null; root.removeView(v); v.destroy();
        }
        js("RR.setPip(" + isInPip + ")");
        if (!isInPip) {
            // Si al salir de la ventana flotante la app quedó detenida, la cerraron con la X
            if (detenido && pantallaEncendida()) { finish(); return; }
            hideSystemUi();
        }
    }

    private boolean detectarTV() {
        UiModeManager ui = (UiModeManager) getSystemService(UI_MODE_SERVICE);
        if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        PackageManager pm = getPackageManager();
        return pm.hasSystemFeature("android.software.leanback")
                || pm.hasSystemFeature("android.hardware.type.television");
    }

    /** Inicia o actualiza la notificación de reproducción (solo celular). */
    private void actualizarServicio() {
        if (esTV || transmitiendo) return;
        Intent s = new Intent(this, PlaybackService.class).putExtra(PlaybackService.EXTRA_PAUSADO, pausado);
        try {
            if (!servicioIniciado && Build.VERSION.SDK_INT >= 26) startForegroundService(s);
            else startService(s);
            servicioIniciado = true;
        } catch (Exception e) {
            try { if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); } catch (Exception ignored) { }
        }
    }

    private void detenerServicio() {
        try { stopService(new Intent(this, PlaybackService.class)); } catch (Exception ignored) { }
    }

    /** Intro vintage (encendido de TV antigua) sobre el reproductor, que carga por detrás. */
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void mostrarIntro() {
        intro = new WebView(this);
        intro.setBackgroundColor(Color.BLACK);
        intro.setFocusable(false);
        WebSettings s = intro.getSettings();
        s.setJavaScriptEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        intro.addJavascriptInterface(new IntroBridge(this), "Intro");
        root.addView(intro, new FrameLayout.LayoutParams(-1, -1));
        intro.loadUrl("file:///android_asset/intro.html");
        handler.postDelayed(this::ocultarIntro, 7000); // por si acaso
    }

    /** Puente para que intro.html avise cuando termina. */
    public static final class IntroBridge {
        private final MainActivity a;
        IntroBridge(MainActivity a) { this.a = a; }
        @JavascriptInterface
        public void done() { a.handler.post(a::ocultarIntro); }
    }

    private void ocultarIntro() {
        final WebView v = intro;
        if (v == null) return;
        intro = null;
        v.animate().alpha(0f).setDuration(600).withEndAction(() -> {
            root.removeView(v);
            v.destroy();
            web.requestFocus();
        }).start();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.addJavascriptInterface(new AppBridge(this), "App");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!esTV) view.evaluateJavascript(VISIBLE_JS, null);
                // Entrega a la interfaz el estado actual
                js("RR.setCastAvailable(" + castDisponible + ")");
                if (pausado) js("RR.setPaused(true)");
                if (transmitiendo) js("RR.setCasting(true," + q(castTv) + ")");
                if (updVersion > 0) js("RR.updateAvailable(" + q("1." + updVersion) + "," + q(updNotas) + ",false)");
                if (enPip) js("RR.setPip(true)");
                js(insetsJs);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (!esTV) view.evaluateJavascript(VISIBLE_JS, null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                // Archivos propios de la interfaz (fuentes, logo, reproductor) desde la app
                android.net.Uri uri = req.getUrl();
                String path = uri.getPath();
                if (path != null && path.startsWith("/__app/") && "panel.tvstream.cl".equals(uri.getHost())) {
                    return recursoLocal(path.substring("/__app/".length()));
                }
                // Solo observa: si el reproductor pide un .m3u8, ese es el enlace para Chromecast
                final String u = uri.toString();
                if (cast != null && u.toLowerCase().contains(".m3u8")) {
                    handler.post(() -> { if (cast != null) cast.enlaceDetectado(u); });
                }
                return null;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) retryLater();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return false; // todo se queda dentro de la app
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customViewCallback = callback;
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
                web.setVisibility(View.GONE);
                hideSystemUi();
            }

            @Override
            public void onHideCustomView() {
                exitCustomView();
            }
        });
    }

    private void loadPlayer() {
        cargado = true;
        String html = readAsset("player.html");
        if (!esTV) html = html.replace("<head>", "<head><script>" + VISIBLE_JS + "</script>");
        web.loadDataWithBaseURL(BASE_URL, html, "text/html", "UTF-8", null);
    }

    private final Runnable reintento = this::loadPlayer;

    private void retryLater() {
        handler.removeCallbacks(reintento);
        handler.postDelayed(reintento, 5000);
    }

    private void exitCustomView() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        if (customViewCallback != null) customViewCallback.onCustomViewHidden();
        customViewCallback = null;
        web.setVisibility(View.VISIBLE);
        hideSystemUi();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        String dir = null;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: dir = "up"; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: dir = "down"; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: dir = "left"; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dir = "right"; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: dir = "ok"; break;
        }
        if (dir != null && privacidad != null) {
            // En la política de privacidad las flechas desplazan la página
            return super.dispatchKeyEvent(event);
        }
        if (dir != null) {
            // Flechas y OK: las maneja la interfaz (foco visible propio)
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (intro != null) { ocultarIntro(); return true; }
                js("RR.key('" + dir + "')");
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (code) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if (intro != null) { ocultarIntro(); return true; }
                    setPausado(!pausado);
                    return true;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_CHANNEL_UP:
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                    js("RR.reload()"); // recargar señal
                    return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Atrás: cierra lo abierto; en el celular pasa a la ventana flotante; en el TV pide confirmar. */
    private void atras() {
        if (privacidad != null) { cerrarPrivacidad(); return; }
        if (intro != null) { ocultarIntro(); return; }
        if (customView != null) { exitCustomView(); return; }
        if (uiAbierta) { js("RR.key('back')"); return; }
        if (!esTV) {
            if (entrarPip()) return;
            finish();
            return;
        }
        long ahora = System.currentTimeMillis();
        if (ahora - ultimoAtras > 2500) {
            ultimoAtras = ahora;
            js("RR.toast('Presiona Atrás otra vez para salir')");
            return;
        }
        finish();
    }

    /** Muestra la política de privacidad dentro de la app. Atrás la cierra. */
    @SuppressLint("SetJavaScriptEnabled")
    void abrirPrivacidad() {
        if (privacidad != null) return;
        privacidad = new WebView(this);
        privacidad.setBackgroundColor(Color.WHITE);
        privacidad.getSettings().setJavaScriptEnabled(true);
        privacidad.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (u.startsWith("mailto:")) {
                    try { startActivity(new Intent(Intent.ACTION_SENDTO, req.getUrl())); } catch (Exception ignored) { }
                    return true;
                }
                return false;
            }
        });
        int top = 0;
        try { top = Integer.parseInt(insetsJs.replaceAll("^RR\\.setInsets\\((\\d+),.*$", "$1")); } catch (Exception ignored) { }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        lp.topMargin = Math.round(top * getResources().getDisplayMetrics().density);
        root.addView(privacidad, lp);
        privacidad.setFocusable(true);
        privacidad.requestFocus();
        privacidad.loadUrl(PRIVACIDAD_URL);
        js("RR.toast('Atrás para volver al canal')");
    }

    private void cerrarPrivacidad() {
        if (privacidad == null) return;
        root.removeView(privacidad);
        privacidad.destroy();
        privacidad = null;
        web.requestFocus();
    }

    // ---------- Puente con la interfaz (player.html) ----------

    /** Métodos que la interfaz puede llamar. Todo se ejecuta en el hilo principal. */
    public static final class AppBridge {
        private final MainActivity a;
        AppBridge(MainActivity a) { this.a = a; }
        private void run(Runnable r) { a.handler.post(() -> { if (!a.isFinishing()) r.run(); }); }

        @JavascriptInterface public void togglePause() { run(() -> a.setPausado(!a.pausado)); }
        @JavascriptInterface public void reload() { run(() -> a.js("RR.reload()")); }
        @JavascriptInterface public void pip() { run(() -> { if (!a.entrarPip()) a.js("RR.toast('La ventana flotante no está disponible en este equipo')"); }); }
        @JavascriptInterface public void cast() { run(() -> { if (a.cast != null) a.cast.abrirSelector(); }); }
        @JavascriptInterface public void stopCast() { run(() -> { if (a.cast != null) a.cast.detener(); }); }
        @JavascriptInterface public void checkUpdates() { run(() -> a.actualizador.revisar(true)); }
        @JavascriptInterface public void startUpdate() { run(() -> a.actualizador.descargar()); }
        @JavascriptInterface public void laterUpdate() { }
        @JavascriptInterface public void cancelUpdate() { run(() -> a.actualizador.cancelar()); }
        @JavascriptInterface public void openInstallSettings() { run(() -> a.actualizador.abrirPermiso()); }
        @JavascriptInterface public void uiState(boolean abierta) { run(() -> a.uiAbierta = abierta); }
        @JavascriptInterface public void privacy() { run(a::abrirPrivacidad); }
        @JavascriptInterface public void openStore() { run(() -> a.actualizador.abrirTienda()); }
        @JavascriptInterface public void dismissStoreNotice() { run(() -> a.actualizador.descartarAvisoTienda()); }
        @JavascriptInterface public String info() {
            try {
                JSONObject o = new JSONObject();
                o.put("tv", a.esTV);
                o.put("pip", a.pipDisponible());
                o.put("store", BuildConfig.FLAVOR);
                o.put("version", a.actualizador != null ? a.actualizador.versionInstalada() : "");
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
    }

    // ---------- Actualizaciones: la interfaz muestra los avisos ----------

    @Override public void hay(int version, String notas, boolean ofrecer) {
        updVersion = version;
        updNotas = notas;
        js("RR.updateAvailable(" + q("1." + version) + "," + q(notas) + "," + ofrecer + ")");
    }
    @Override public void progreso(int pct) { js("RR.updateProgress(" + pct + ")"); }
    @Override public void fallo() { js("RR.updateFailed()"); }
    @Override public void permiso() { js("RR.updateNeedsPermission()"); }
    @Override public void instalando() { js("RR.updateInstalling()"); }
    @Override public void sinNovedad() { js("RR.noUpdate()"); }
    @Override public void errorRevision() { js("RR.updateCheckFailed()"); }
    @Override public void avisoTienda(String titulo, String texto) {
        js("RR.storeNotice(" + q(titulo) + "," + q(texto) + ")");
    }

    /** Entrega un archivo de assets/ui/ a la interfaz. */
    private WebResourceResponse recursoLocal(String nombre) {
        if (nombre.contains("..")) return null;
        String tipo = "application/octet-stream";
        if (nombre.endsWith(".woff2")) tipo = "font/woff2";
        else if (nombre.endsWith(".png")) tipo = "image/png";
        else if (nombre.endsWith(".js")) tipo = "application/javascript";
        try {
            WebResourceResponse r = new WebResourceResponse(tipo, "UTF-8", getAssets().open("ui/" + nombre));
            java.util.Map<String, String> h = new java.util.HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "max-age=86400");
            r.setResponseHeaders(h);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_SALIR, false)) finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (actualizador != null) actualizador.alVolver(); // vuelve de activar el permiso de instalación
    }

    @Override
    protected void onStart() {
        super.onStart();
        detenido = false;
        if (web == null) return;
        web.onResume();
        if (!cargado) loadPlayer();
        if (!esTV && !isFinishing()) actualizarServicio();
    }

    @Override
    protected void onStop() {
        super.onStop();
        detenido = true;
        if (web == null) return;
        if (esTV || isFinishing()) {
            // TV: al salir se corta la señal
            handler.removeCallbacks(reintento);
            web.loadUrl("about:blank");
            web.onPause();
            cargado = false;
        }
        else if (enPip && pantallaEncendida()) {
            // Cerraron la ventana flotante con la X: se detiene todo
            finish();
        }
        // Celular: sigue sonando (pantalla bloqueada o sin ventana flotante); refresca la notificación
        else actualizarServicio();
    }

    private boolean pantallaEncendida() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (cast != null) { cast.liberar(); cast = null; }
        if (!esTV) {
            try { unregisterReceiver(controles); } catch (Exception ignored) { }
            detenerServicio();
        }
        if (intro != null) { intro.destroy(); intro = null; }
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    private void hideSystemUi() {
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.hide(WindowInsetsCompat.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "<html><body style='background:#000'></body></html>";
        }
    }
}
