# APK Android

La configuración actual genera un APK con `arm64-v8a` y `armeabi-v7a`.
Las dos bibliotecas del motor aumentan el tamaño frente a la medida ARM64
histórica que aparece más abajo.

Las bibliotecas nativas se comprimen dentro del APK. Android las extrae al
instalar: el tamaño del archivo APK y el almacenamiento ocupado en el teléfono
son medidas diferentes.

La variante `release` activa R8 y la reducción de recursos; `debug` conserva las
herramientas de desarrollo. Para distribuir la versión pequeña, usar Android
Studio → Build → Generate Signed App Bundle / APK → APK → release, con la clave
de firma propia. Conservar esa clave para las actualizaciones.

Compilación medida el 21 de septiembre de 2026: `RMusic-arm64.apk`,
31 429 887 bytes (31,43 MB decimales / 29,97 MiB), por debajo del objetivo
de 60–70 MB. Ubicación: `app/build/outputs/apk/release/RMusic-arm64.apk`.
La copia instalable está firmada con la clave local de desarrollo; para una
publicación oficial, generar la versión con la clave de distribución propia.
La compilación release y la verificación de firma terminaron correctamente.
Esta copia incluye el Inicio basado en extensiones y la reproducción de enlaces directos.
Incluye peticiones por bloques y cambio de fuente ante rechazos del servidor de audio.
No se instaló ni se probaron funciones en el teléfono.
No se retiraron las extensiones, el motor de descargas ni el procesamiento de audio.
