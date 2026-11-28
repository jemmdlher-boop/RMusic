# FFmpeg calls these Java classes through JNI; preserve the native bridge.
-keep class com.antonkarpenko.ffmpegkit.** { *; }

# WorkManager creates persisted workers by their class names.
-keep class com.rmusic.player.ExtensionDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ---- Publicación: ofuscación y limpieza ----
# Todas las clases renombradas viven en un único paquete sin nombre legible.
-repackageclasses ''
-allowaccessmodification
# Sin nombres de archivo fuente en las trazas (se recuperan con build/outputs/mapping/release/mapping.txt).
-renamesourcefileattribute ''
-keepattributes LineNumberTable

# Los registros de diagnóstico (verbose, debug, info y warn) se eliminan de la APK de publicación.
# Log.e se conserva para poder diagnosticar fallos graves.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static boolean isLoggable(java.lang.String, int);
}

# El receptor del instalador se declara en el manifiesto (AAPT ya genera su regla; se deja explícito).
-keep class com.rmusic.player.update.UpdateInstallReceiver { <init>(); }
