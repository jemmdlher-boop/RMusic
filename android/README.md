# RMusic

## Navegación (Android)

- Barra inferior flotante con cuatro secciones: **Inicio**, **Buscar**, **Biblioteca** y **Descargas**. Descargas muestra un contador con las descargas en curso.
- **Biblioteca** reúne Canciones, Álbumes, Playlists y Favoritos con chips de sección. Desde ahí se crean las playlists y se reproducen todos los favoritos.
- Ajustes se abre con el engranaje de Inicio, Biblioteca o Descargas. Está organizado en Apariencia, Biblioteca y letras, Música en línea, Almacenamiento y Acerca de. La app ya no usa cuenta de Google: todo se guarda en el teléfono.
- El reproductor completo incluye un temporizador de apagado (15–90 min).
- Se retiraron funciones sin uso: estadísticas semanales que no se mostraban, el aviso «Mostrar tiempo de inicio» la elección de proveedor principal y el catálogo de extensiones.

## RMusic Connect

Mientras la aplicación está abierta, el teléfono puede actuar como intermediario para Roku dentro de la misma Wi-Fi. También detecta automáticamente una laptop con RMusic y la usa como coordinador principal para compartir canción, posición y controles; si no hay laptop, el teléfono anuncia su propio servicio local.

## Inicio y reproducción en línea (Android)

- Inicio muestra las secciones de Spotify (canciones en tendencia, artistas, álbumes, radios y rankings) en el idioma del teléfono. Si no hay secciones, busca contenido relacionado con un artista de la biblioteca local.
- Pulsa una canción del catálogo o el botón de reproducir en la búsqueda para escuchar sin guardar un archivo en Música/RMusic. Descargar sigue siendo una acción independiente.
- El reproductor lee el audio por bloques de 1 MB con una caché temporal, por eso se puede adelantar a cualquier punto. Si un enlace se rechaza, primero se renueva el del mismo archivo y luego se pasa al siguiente candidato (como máximo tres). Los rechazos HTTP 401/403 se distinguen de los errores generales de conexión.
- Sin conexión no se descarta nada: la sesión, el enlace y el formato siguen siendo válidos. Cuando la red vuelve (`engine/NetworkMonitor.kt`), Inicio, la búsqueda, la canción, la letra, las portadas y las descargas que fallaron se vuelven a pedir solas. Una canción cortada menos de 10 minutos sigue sonando; tras un corte más largo queda lista, en pausa.
- La app no espera a que Android confirme la red. Si el Wi-Fi sigue encendido y es el módem el que pierde internet, Android vuelve a comprobarlo cada vez con menos frecuencia (hasta cada 10 minutos). Por eso, cuando nadie responde, `NetworkMonitor` pregunta cada pocos segundos (cada 30 con la app en segundo plano) y, en cuanto un servidor contesta, repite lo que falló y avisa a Android. «No hay conexión a internet» solo se muestra si el teléfono no tiene ninguna red.
- La reproducción requiere Internet y depende de la disponibilidad de Spotify y YouTube.

## Motor de música (Android)

RMusic trae su propio motor en Kotlin (`app/src/main/java/com/rmusic/player/engine`), activo siempre y sin nada que instalar:

- **Spotify Web** (`SpotifyWeb.kt`): sesión anónima del reproductor web (sin cuenta ni claves de desarrollador) para Inicio, búsqueda por categorías, álbumes, artistas, playlists y portadas. La sesión se guarda en el teléfono y se renueva sola.
- **YouTube Music** (`YouTubeMusic.kt`): busca la grabación que coincide en título, artista y duración, la recuerda 30 días y obtiene el enlace de audio directo. Primero usa el cliente VISIONOS (Opus 251 o AAC 140) y, si falla, el formato 18 del cliente ANDROID. Ambos aceptan pedidos por rangos en cualquier punto del archivo; ANDROID_VR e IOS ya no se usan porque YouTube solo les sirve el primer MB.
- **Descargas** (`MusicEngine.download` + `ExtensionDownloadWorker.kt`): bajan el audio por rangos, lo preparan con FFmpeg (etiquetas y portada) y lo publican en Música/RMusic mediante MediaStore. Calidades: Opus (mejor calidad) o AAC M4A (más compatible).
- Las canciones guardadas con origen `spotify-web` o `rmusic-spotify-youtube` siguen funcionando: conservan su ID de Spotify.
- Estas APIs no son oficiales y pueden cambiar; si Spotify o YouTube piden verificación, la función afectada deja de responder hasta actualizar el motor.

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
- Las letras se conservan localmente para escuchas sin conexión. Las búsquedas sin sincronización se vuelven a permitir tras una hora, al reproducir o actualizar la biblioteca. Si el servicio de letras no respondió, se repiten en cuanto vuelve la conexión.
- Windows también lee archivos .lrc junto al audio.
- Si no existe una versión sincronizada compatible en LRCLIB, se conserva el texto sin sincronizar. No se generan tiempos artificiales.

## Fluidez

- Android solicita 90 Hz cuando el dispositivo ofrece ese modo; en pantallas que saltan de 60 a 120 Hz solicita 120 Hz, sin cambiar resolución. El sistema puede limitarlo por batería o temperatura.
- Windows utiliza aceleración gráfica y las animaciones siguen la frecuencia configurada del monitor. Si un controlador provoca problemas, se puede iniciar con `--software-rendering`.
- Se evita recalcular el desenfoque de pantallas cubiertas, desplazar repetidamente la misma línea de letra y extraer otra vez la paleta al marcar favoritos.
- No se ha medido ni garantizado una tasa sostenida de 90 fps en dispositivos físicos.

## Búsqueda y descargas (solo Android)

- Buscar ofrece Todo, Canciones, Álbumes, Artistas y Playlists; la pestaña inicial se elige en Ajustes > Descargas.
- Las descargas usan una cola persistente de WorkManager, con cancelación, reintento y opción de solo Wi-Fi. Se comprueban con FFmpeg antes de publicarse en Music/RMusic; los errores no se presentan como canciones terminadas.
- Android 8 y 9 solicitan permiso de escritura. La biblioteca observa las canciones incorporadas y busca sus letras automáticamente en LRCLIB.

## Validación Android

`DownloadSearchTest` comprueba categorías, resultados mixtos y la coincidencia de grabaciones de YouTube. `EngineLiveTest` comprueba FFmpeg en el teléfono; con `-e live true` también prueba Inicio, búsqueda, álbum, enlace de audio y descarga contra la red real.

## Buscador de descargas por categorías

- Barra redondeada con búsqueda desde el teclado y botón para limpiar.
- Filtros Todo, Canciones, Álbumes, Artistas y Playlists.
- Resultados agrupados, avatares circulares para artistas y tarjetas con los colores dinámicos de RMusic.
- Orden por relevancia, nombre A–Z o nombre Z–A.
- Navegación a álbumes y artistas, con retorno a los resultados; las canciones conservan la acción de descarga.
- Validación: APK y Android Lint correctos; tres pruebas en teléfono, incluida búsqueda mixta y apertura de álbum real con Spotify Web. Revisión visual con la consulta Junior H.
