# RMusic — Android

Esta carpeta conserva el nombre `RMusic-64bit`, pero la configuración actual
empaqueta ARM de 64 bits (`arm64-v8a`) y ARM de 32 bits (`armeabi-v7a`). El motor
ARM64 viene en `app/libs/gobackend.aar`; el ARM32 está en
`app/src/main/jniLibs/armeabi-v7a/libgojni.so`.

Abre esta carpeta en Android Studio y genera el APK. La integración de Spotify
Web + YouTube Music está incluida en el mismo paquete para ambas arquitecturas.
