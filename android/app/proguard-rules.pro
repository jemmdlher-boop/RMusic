# Go and FFmpeg call these Java classes through JNI; preserve the native bridge.
-keep class go.** { *; }
-keep class gobackend.** { *; }
-keep class com.antonkarpenko.ffmpegkit.** { *; }

# WorkManager creates persisted workers by their class names.
-keep class com.rmusic.player.ExtensionDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
