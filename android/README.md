# RMusic

## RMusic Connect

Mientras la aplicación está abierta, el teléfono puede actuar como intermediario para Roku dentro de la misma Wi-Fi. También detecta automáticamente una laptop con RMusic y la usa como coordinador principal para compartir canción, posición y controles; si no hay laptop, el teléfono anuncia su propio servicio local.

## Inicio y reproducción en línea (Android)

- Inicio muestra el contenido de `getHomeFeed` de la extensión seleccionada. Si no ofrece Inicio, busca contenido relacionado con un artista de la biblioteca local. Se conservan canciones locales y playlists.
- Pulsa una canción del catálogo o el botón de reproducir en la búsqueda para escuchar sin guardar un archivo en Música/RMusic. Descargar sigue siendo una acción independiente.
- El reproductor usa una caché temporal progresiva con una respuesta HTTP continua. Si un enlace falla al abrirse, intenta otras fuentes con un límite de tres candidatos por proveedor; se puede cancelar la preparación. Los rechazos HTTP 401/403 se distinguen de los errores generales de conexión.
- La reproducción requiere Internet, una extensión activa y acceso válido al proveedor. El motor resuelve enlaces HTTPS directos en un entorno aislado, conserva las cabeceras solo en memoria y no ejecuta la transferencia de archivo de la extensión.
- Las extensiones que necesitan preparar, convertir o descifrar un archivo no ofrecen reproducción directa mediante este adaptador. En ese caso se intenta otro proveedor activo y, si ninguno resuelve audio, se muestra un aviso. La disponibilidad depende de cada servicio.
- El Inicio usa tarjetas uniformes y la paleta dinámica de la aplicación. Se retiró la antigua sección externa «Más de tus artistas».

## Ajustes y catálogo de extensiones (Android)

- Abre Ajustes con el engranaje de Inicio. Las tarjetas agrupan extensiones, apariencia, biblioteca, letras, descargas y caché.
- Los controles de color dinámico, desenfoque, alta fluidez, letras automáticas, SoundCloud y descargas por Wi-Fi guardan la preferencia y se aplican en la app.
- Android incluye una única extensión: `rmusic-spotify-youtube` 0.2.0. Spotify Web aporta Inicio, búsquedas, álbumes, artistas, playlists y portadas; YouTube Music aporta audio directo para reproducción y descargas.
- En la primera apertura tras actualizar, se verifica e instala el paquete incluido y después se retiran las extensiones anteriores. Se conservan música descargada, playlists, letras, cuenta y preferencias de apariencia.
- El catálogo usa exclusivamente el paquete incluido y no vuelve a importar proveedores del antiguo repositorio. El acceso a la música sigue necesitando Internet y depende de la disponibilidad de Spotify y YouTube.
- Las canciones guardadas con origen `spotify-web` se resuelven mediante el proveedor unificado conservando sus identificadores de Spotify.
- La instalación valida SHA-256, identidad, versión, estructura ZIP y límites de tamaño. Guarda el paquete en el espacio privado de RMusic; permite desinstalarlo sin borrar canciones.
- Los paquetes instalados se ejecutan mediante el motor de extensiones. Cada proveedor conserva sus requisitos de acceso y sus capacidades de búsqueda y descarga.
- La caché de portadas se puede limpiar sin eliminar música, letras ni extensiones. La carpeta de descarga mostrada es informativa: Music/RMusic.
- Validación: compilación Kotlin y pruebas de rechazo de paquetes alterados, sin manifiesto, con rutas inseguras o expansión excesiva. Pendiente de empaquetado APK y revisión visual en teléfono.

Reproductor Android nativo para la musica almacenada en el dispositivo.

## Abrir en Android Studio

1. Selecciona `File > Open`.
2. Abre la carpeta `RMusic` completa, no la carpeta `app`.
3. Acepta `Trust Project` y espera la sincronizacion de Gradle.
4. Conecta el telefono con depuracion USB e instalacion por USB activadas.
5. Selecciona el telefono y pulsa el boton verde de ejecutar.

## Funciones restauradas

- Biblioteca local con actualizacion al deslizar hacia abajo.
- Canciones, albumes agrupados, favoritos y playlists locales.
- Portadas integradas y mosaicos de cuatro portadas para playlists.
- Busqueda y varios criterios de ordenamiento.
- Reproduccion en segundo plano, mini reproductor y pantalla completa.
- Interfaz que adapta el color a la cancion actual.
- Letras sincronizadas o completas mediante LRCLIB.
- Estadisticas locales de canciones mas escuchadas y recientes.
- Audios de WhatsApp ocultos.

## Apariencia Android

- Fondos oscuros teñidos con el color de la portada en biblioteca, playlists y reproductor.
- Acentos animados desde la portada; color del sistema en Android 12 o superior cuando no hay canción seleccionada.
- Transición de portada compartida entre mini reproductor y reproductor completo, al abrir y cerrar.
- Portada ambiental desenfocada en el reproductor, sin recalcular desenfoque en la biblioteca cubierta. El desenfoque nativo requiere Android 12; en versiones anteriores se conserva una imagen tenue.

## Apariencia Windows

- Superficies oscuras con matices de color y acentos animados extraídos de la portada.
- Transición hero al abrir y cerrar el reproductor; respeta la preferencia de movimiento reducido del sistema.
- Portada ambiental desenfocada y desenfoque detrás de diálogos.
- Apertura por teclado desde la portada del mini reproductor y restauración del foco al cerrar.

## Letras automáticas (Android y Windows)

- Al cargar la biblioteca se buscan letras para canciones sin sincronización guardada.
- Android observa cambios en la biblioteca de audio mientras la app está activa; Windows inicia la búsqueda al importar archivos o carpetas.
- Se priorizan letras sincronizadas; la búsqueda alternativa comprueba título, artista y duración (diferencia máxima de tres segundos).
- Las letras se conservan localmente para escuchas sin conexión. Las búsquedas sin sincronización se vuelven a permitir tras una hora, al reproducir o actualizar la biblioteca.
- Windows también lee archivos .lrc junto al audio.
- Si no existe una versión sincronizada compatible en LRCLIB, se conserva el texto sin sincronizar. No se generan tiempos artificiales.

## Fluidez

- Android solicita 90 Hz cuando el dispositivo ofrece ese modo; en pantallas que saltan de 60 a 120 Hz solicita 120 Hz, sin cambiar resolución. El sistema puede limitarlo por batería o temperatura.
- Windows utiliza aceleración gráfica y las animaciones siguen la frecuencia configurada del monitor. Si un controlador provoca problemas, se puede iniciar con `--software-rendering`.
- Se evita recalcular el desenfoque de pantallas cubiertas, desplazar repetidamente la misma línea de letra y extraer otra vez la paleta al marcar favoritos.
- No se ha medido ni garantizado una tasa sostenida de 90 fps en dispositivos físicos.

## Búsqueda y descargas (solo Android)

- Ajustes > Extensiones instala, actualiza, activa y elimina paquetes `.sflx` verificados con SHA-256. El motor Goja de SpotiFLAC 4.9.6 ejecuta el código de cada proveedor y valida sus requisitos.
- Buscar permite elegir un proveedor instalado, su calidad de audio y sus ajustes. Los filtros de canciones se leen del manifiesto de cada extensión.
- La extensión unificada ofrece metadatos de Spotify Web y audio de YouTube Music; los botones de descarga dependen de la capacidad declarada por el proveedor. Las letras siguen utilizando los mecanismos de búsqueda de RMusic.
- Los servicios que requieren verificación abren su página desde «Verificar acceso». El motor valida el estado del enlace de retorno antes de intercambiar la sesión. Las credenciales se cifran con una clave protegida por Android Keystore y se excluyen de copias de seguridad.
- Las descargas de extensiones usan una cola persistente de WorkManager, con cancelación y opción de conexión no medida. Se preparan y comprueban con FFmpeg antes de publicarse en Music/RMusic mediante MediaStore; los errores no se presentan como canciones terminadas.
- Android 8 y 9 solicitan permiso de escritura. La biblioteca observa las canciones incorporadas y busca sus letras automáticamente.
- El adaptador SoundCloud integrado anterior sigue disponible para recuperar sus descargas existentes.
- La disponibilidad de audio, las regiones y los requisitos de acceso dependen de cada servicio. Instalar una extensión no garantiza que sus servidores estén disponibles.

## Motor y validación Android

El código original y su licencia están en `third_party/spotiflac-mobile`. `scripts/build_extension_backend.py` genera `app/libs/gobackend.aar` para ARM de 32 y 64 bits. Requiere Go >=1.26.6, NDK 29.0.14206865 y JDK.

La prueba `ExtensionRuntimeTest` comprueba en Android la instalación, ejecución inicial, activación, desactivación y eliminación de los ocho paquetes incluidos, sus capacidades y la ejecución de FFmpeg. La opción `liveSearch=true` añade búsquedas de red y registra los resultados por proveedor; esos resultados dependen de servicios externos.

Se ejecutaron compilación APK, análisis Android Lint y pruebas en un teléfono Android 16. No se han verificado descargas reales en todos los servicios ni se ha medido una tasa sostenida de 90 fps.

## Buscador de descargas por categorías

- Barra redondeada con selector de proveedor, búsqueda desde el teclado y botón para limpiar.
- Filtros Todo, Canciones, Álbumes, Artistas y Playlists según las capacidades del proveedor.
- Resultados agrupados, avatares circulares para artistas y tarjetas con los colores dinámicos de RMusic.
- Orden por relevancia, nombre A–Z o nombre Z–A.
- Navegación a álbumes y artistas, con retorno a los resultados; las canciones conservan la acción de descarga cuando el proveedor la ofrece.
- Validación: APK y Android Lint correctos; tres pruebas en teléfono, incluida búsqueda mixta y apertura de álbum real con Spotify Web. Revisión visual con la consulta Junior H.
