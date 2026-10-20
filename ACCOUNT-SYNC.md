# Cuenta de Google y playlists

Android 1.5.0 verifica el inicio de sesión en el servicio RMusic y utiliza una sesión propia cifrada en el teléfono. No guarda el token de Google.

1. Instala la actualización conservando los datos de la aplicación.
2. En Ajustes > Cuenta, inicia sesión con Google. Si ya usabas el perfil local de la versión anterior, cierra sesión y vuelve a entrar una vez.
3. Pulsa Sincronizar playlists. Las siguientes sincronizaciones son automáticas mientras la aplicación permanece abierta.
4. En PC, abre Ajustes > Vincular cuenta. En Roku, abre Conectar > Vincular cuenta. Ambos muestran un código temporal.
5. En Android, abre Ajustes > Cuenta > Vincular PC o Roku e introduce el código que aparece en el dispositivo que quieres autorizar.

Se comparten nombres, orden y metadatos de las canciones de tus playlists. Los archivos descargados y las rutas privadas permanecen en cada dispositivo. Cuando falta un archivo local, RMusic busca una versión en línea al reproducirlo. La disponibilidad depende del proveedor.

Los cambios simultáneos de una misma playlist se conservan como copias para evitar sobrescribir contenido. Sin conexión se mantienen los cambios locales hasta la siguiente sincronización. Cerrar sesión conserva las playlists locales, pero no las publica en otra cuenta.

## Configuración para compilar

El ID OAuth web público se configura con GOOGLE_WEB_CLIENT_ID en gradle.properties. Registra también un cliente Android de paquete com.rmusic.player con el SHA-1 del certificado utilizado para firmar la APK. La bienvenida permite continuar sin cuenta.

El servicio HTTPS se configura con rmusic.cloud.url en local.properties o RMUSIC_CLOUD_URL como propiedad Gradle. Ese archivo privado no se publica. El servidor debe usar el mismo ID OAuth para verificar los tokens.

## Persistencia del servicio

Las bibliotecas y sesiones se guardan en el directorio de datos del servidor. Debe tener almacenamiento persistente montado en /data y copias de seguridad. El archivo de despliegue lo declara, pero eso no confirma que el disco esté contratado o montado en la instancia real. Sin almacenamiento persistente, un redespliegue puede borrar las bibliotecas y obligar a vincular los dispositivos nuevamente.

## Verificación

Compilación y análisis Android, validación del canal Roku y pruebas automáticas de sincronización y aislamiento de cuentas. La comprobación con una cuenta real y los tres dispositivos físicos sigue pendiente; no se garantiza disponibilidad del catálogo o del audio por esta función.
