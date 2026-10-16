# Integración del motor de extensiones

Fuente: SpotiFLAC-Mobile-main.zip proporcionado por el usuario, versión 4.9.6.
Licencia MIT incluida en LICENSE. El código Go original permanece sin cambios.

## Implementado

- Biblioteca Go/Goja ARM y ARM64 compilada con dependencias verificadas por go.sum.
- Catálogo conectado a instalación, actualización, activación y eliminación reales.
- Búsqueda por proveedor con filtros declarados por el manifiesto y cancelación.
- Formularios de ajustes por proveedor y selección de calidad.
- Verificación de sesiones mediante callbacks de un solo uso validados por el motor.
- Almacenamiento cifrado con Android Keystore en noBackupFilesDir.
- Cola WorkManager y publicación de audio comprobado en MediaStore.
- Procesamiento FFmpeg estructurado, incluido ffmpeg.mov_key; métodos desconocidos fallan sin publicar audio.
- Proveedores de letras instalados como alternativa a LRCLIB, conservando la atribución.

## Construcción

scripts/build_extension_backend.py --check comprueba Go >=1.26.6,
NDK 29.0.14206865 y JAVA_HOME. Sin --check genera app/libs/gobackend.aar.
Las herramientas y cachés del motor se guardan dentro de work/native-backend.
La versión enviada al motor corresponde a su código upstream 4.9.6; es
independiente de la versión comercial de RMusic. Se conservan las puertas de
versión mínima y capacidades del motor.

## Pruebas y límites

La instrumentación prueba los ocho paquetes en un dispositivo Android real
sin alterar los proveedores instalados por el usuario. Las búsquedas de red
son una prueba opcional y generan un informe por servicio. No se afirma que
las descargas de todos los servicios o todas las calidades estén verificadas.
WorkManager puede aplazar trabajos por batería, conexión y restricciones del
sistema, y sus trabajos normales tienen el límite de ejecución de Android.

## Resultado de búsquedas en teléfono (20 de septiembre de 2026)

Spotify Web: 5 resultados; Amazon Music: 14; Apple Music: 5;
SoundCloud: 5; YouTube Music: 12; Deezer: 5; TIDAL: 5.
Consulta de prueba: Daft Punk. Qobuz respondió que requiere verificación de
sesión; se ofrece «Verificar acceso» en RMusic. Estos números describen una
prueba puntual, no una garantía de disponibilidad futura.

La prueba opcional de descarga real no terminó: ADB perdió la conexión con
el teléfono. No se cuenta como una descarga verificada. La compilación APK
y el análisis Lint se ejecutan por separado de esa comprobación.

## Validación final

Tras reconectar el teléfono, la descarga reveló que el contrato upstream
requiere el identificador de origen en el campo heredado spotify_id, además
de provider_track_id. Se corrigió en el constructor común de peticiones usado
por RMusic y por la prueba. El APK corregido compiló y pasó Android Lint.
La instalación posterior fue rechazada por el teléfono con
INSTALL_FAILED_USER_RESTRICTED (Install canceled by user). No se repitió la
instalación ni se considera verificada la descarga completa tras la corrección.

APK: app/build/outputs/apk/debug/app-debug.apk.
Para compilar en Windows con el fallo de sockets local se puede usar
scripts/build_android.ps1 -JdkPath <ruta-del-JDK>; el ajuste solo afecta al
proceso de compilación y no cambia la configuración del sistema.

## Repetición de instalación y descarga completada

Se instaló correctamente el APK corregido por USB usando adb install -r.
La instrumentación con liveDownload=true terminó con OK (1 test) en 9.562 s.
Se descargó una pista real de SoundCloud, se comprobó que el archivo no estaba
vacío y FFprobe confirmó una pista de audio. El archivo temporal de prueba
se eliminó; la aplicación RMusic se conservó instalada. Esta comprobación
no valida las descargas de todos los demás proveedores ni todas las calidades.
