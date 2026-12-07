# Reglas de R8 para Recuerdos Retro Chile.
# R8 encoge y renombra el código; aquí se protege lo que se usa "por nombre".

# Puente con la interfaz web (player.html llama App.togglePause(), App.info(), etc.)
# y con la intro (Intro.done()): los métodos deben conservar su nombre.
-keepattributes JavascriptInterface
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class cl.canaltv.app.MainActivity$AppBridge { *; }
-keep class cl.canaltv.app.MainActivity$IntroBridge { *; }

# Chromecast: la clase de opciones se nombra en el manifiesto (meta-data)
-keep class cl.canaltv.app.CastOptionsProvider { *; }

# Mensajes de error legibles en los informes de fallos de Play
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
