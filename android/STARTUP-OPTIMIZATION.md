# Arranque rápido del reproductor en línea

Cómo consigue RMusic que una canción en línea suene enseguida. El enlace de audio lo da el motor
propio (`engine/MusicEngine.kt`, ver README, «Motor de música»).

## Cómo llega el audio ahora

1. **Inicio guardado (como Spotify).** Las primeras canciones de cada pantalla (Inicio,
   resultados de búsqueda, álbumes, playlists) guardan en el teléfono su primer bloque
   de audio (256 KB, unos 12–16 s) junto con el enlace exacto del que salió. Al tocar
   una de ellas, el reproductor empieza con esos bytes sin esperar a la red.
   - 6 canciones por pantalla en Wi-Fi y 2 con datos móviles.
   - Hasta 40 inicios guardados. Sobreviven al cierre de la app hasta que su enlace
     caduca (parámetro `expire` del enlace, con un máximo de 5 h).
   - No se descargan mientras la canción que suena todavía necesita sus bloques.
2. **Descarga por bloques mientras suena.** En vez de una sola respuesta larga, la
   canción se pide en rangos de bytes (`Range: bytes=a-b`): el mismo método que usan las
   descargas. Primero se pide un bloque de 256 KB y
   después bloques de 1 MB. Cada bloque se pide cuando hace falta: la descarga se
   detiene con unos 75 s de audio por delante de lo que ha leído el reproductor y
   continúa al bajar de 45 s.
   - Si un servidor ignora los rangos (responde 200 con el archivo completo), se
     aprovecha esa misma respuesta como descarga continua.
   - Un corte a mitad de bloque continúa exactamente en el último byte guardado.
   - La canción siguiente de la cola descarga solo su primer bloque hasta que se elige.
3. **Enlaces preparados.** Hasta 8 canciones por pantalla en Wi-Fi y 4 con datos
   móviles obtienen su enlace en segundo plano (2 a la vez, máximo 30 por minuto).
   Cada enlace se reutiliza hasta poco antes de su propia caducidad.
4. **Enlace vencido o de otra red.** Si el enlace de un inicio guardado ya no sirve,
   el audio sigue sonando con los bytes guardados mientras se pide uno nuevo. El nuevo
   solo se acepta si informa el mismo tamaño de archivo; así nunca se mezclan bytes de
   archivos distintos.

Además: el motor de música abre la sesión de Spotify y el identificador de YouTube en segundo plano (ya no bloquea la primera
pantalla); los decodificadores Opus y AAC se preparan al abrir la app; la biblioteca
local se indexa una sola vez para que la comprobación de duplicados no retrase la
reproducción.

## Pedir el enlace

Una canción que nunca se reprodujo hace dos peticiones: una búsqueda en YouTube Music y la
petición del enlace (cliente VISIONOS). La coincidencia se recuerda 30 días, así que después
solo hace falta la segunda. El identificador de visitante de YouTube se guarda 3 días.

## Medirlo en el teléfono

Después de tocar una canción en línea, logcat con la etiqueta `RMusicOnline` muestra «Sonó en…»,
«Inicio precargado», «Arranque desde el inicio precargado» y «Audio listo para sonar en N ms».
`RMusicEngine` muestra qué cliente e itag dio el audio y cuánto tardó el motor en iniciarse.
