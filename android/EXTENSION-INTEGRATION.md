# Android 1.4.0 · extensión unificada 0.2.0

Se incluye exactamente `rmusic-spotify-youtube.sflx`, SHA-256
`35dd42d261a8a07e8398e98ba31fd12dcf59d62a69d60ca26405be650c12919e`.
El archivo se conserva idéntico al proporcionado.

La primera inicialización verifica el paquete y activa el proveedor unificado.
Solo después retira los proveedores anteriores y sus archivos de extensión.
No modifica la biblioteca, los archivos de música ni las playlists. La migración
se registra por la huella del paquete y no reinstala en cada apertura una
extensión que el usuario desactivó o desinstaló después.

El catálogo usa los assets incluidos; ya no importa proveedores del registro
anterior. El proveedor unificado aparece en Buscar aunque su nombre incluya
YouTube. Las solicitudes de reproducción y descarga de origen `spotify-web`
conservan el ID de Spotify y se dirigen al proveedor nuevo.

Comprobaciones del 15 de octubre de 2026:

- Compilación de la APK y del APK de pruebas instrumentadas aprobada.
- Revisión lintDebug aprobada, sin errores; permanecen advertencias existentes.
- Cinco pruebas de contrato de la extensión aprobadas.
- Motor nativo de escritorio: instalación y registro del proveedor correctos.
- Consulta real a Spotify: tres resultados para Daft Punk Get Lucky.
- Resolución directa mediante la extensión unificada: muestra HTTP 206,
  audio/webm, 1.024 bytes recibidos.
- La APK contiene un único paquete de extensión y motores ARM32 y ARM64.

La muestra no verifica una canción completa. No había un teléfono conectado
por ADB para ejecutar las pruebas instrumentadas ni verificar escucha en Android.
Las restricciones o verificaciones exigidas por Spotify/YouTube siguen siendo
aplicables.

El código subido no incluye `local.properties`, claves de firma ni datos de
cuentas. `RMUSIC_CLOUD_URL` puede definirse como propiedad Gradle o mediante
`rmusic.cloud.url` en el archivo local; la compilación local conserva la
dirección que usaba previamente.
