# RMusic

Extensión independiente `rmusic-spotify-youtube` para el motor de extensiones de RMusic. Código nuevo, sin importar las extensiones originales ni llamar a servicios de conversión de SpotiFLAC.

Versión 0.1.0 experimental: Spotify Web API proporciona búsqueda de canciones, álbumes, playlists y metadatos. YouTube Music busca coincidencias por título, artista y duración y solicita enlaces directos de audio. No usa el ISRC para buscar en YouTube: conserva el ISRC de Spotify como metadato.

## Instalación

Importa `rmusic-spotify-youtube.sflx` con el administrador de extensiones de RMusic. Configura `spotifyClientId` y `spotifyClientSecret`, o un `spotifyAccessToken` obtenido por ti. Las credenciales se configuran en RMusic y nunca deben incluirse en el repositorio. El token alternativo vence y se reemplaza manualmente; Client Credentials se renueva automáticamente.

Esta implementación usa la API autenticada oficial de Spotify, no el inicio de sesión anónimo del reproductor Web. Requiere una aplicación en Spotify Developers y acceso permitido a sus endpoints. Los permisos de Spotify determinan qué playlists se pueden consultar.

## Roku y Cloud

Copia el paquete en `RMusic-Roku-Nuevo/vendor/extensions` y selecciona el proveedor mediante `RMUSIC_METADATA_PROVIDER=rmusic-spotify-youtube`. El puente prioriza el audio del mismo proveedor que suministra el catálogo. La preparación de Cloud existente copia los archivos de esa carpeta. Configura las credenciales también en el motor que ejecute Cloud; no se publican con el paquete.

El puente debe conservar `spotify_id` de los metadatos al serializar canciones. Cuando el origen sea `rmusic-spotify-youtube`, su identificador es un ID de Spotify, nunca un video ID. Se incluye un parche mínimo del puente en `integration/bridge.patch`.

## Límites actuales

El backend propio de RMusic sigue siendo necesario. YouTube Music usa endpoints internos que pueden cambiar. Esta versión acepta únicamente URLs de audio HTTPS directas sin firma cifrada ni parámetro `n`; no implementa descifrado de firma, generación de PO tokens, autenticación YouTube ni servidores alternativos. Puede fallar con `verification_required` o `direct_audio_unavailable`. No se garantiza reproducción general ni compatibilidad de codecs con todos los Roku.

No incluye vista de artista ni búsqueda de álbumes/artistas/playlists. Las colecciones se abren por su ID. Las pruebas automatizadas usan respuestas simuladas; se debe comprobar reproducción real con credenciales antes de activar esta extensión como fuente principal.

## Desarrollo

`npm test` ejecuta pruebas del contrato y de selección de audio sin conexiones externas. Para empaquetar en PowerShell, ejecuta `./build.ps1`.

Validación local: cinco pruebas automatizadas y carga del paquete en `rmusic-backend.exe`, que reconoce los proveedores de metadatos y audio y comunica la falta de configuración Spotify. La reproducción por Internet no está validada.

Referencia de autenticación: https://developer.spotify.com/documentation/web-api/concepts/authorization
