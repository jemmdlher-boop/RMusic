# Validación de 0.2.0 — 15 de octubre de 2026

- Cinco pruebas automatizadas aprobadas: identidad Spotify, selección de coincidencia, rechazo de resultados incorrectos, ausencia de credenciales Developers y registro/manifiesto.
- Paquete cargado en el motor real `rmusic-backend.exe` en un directorio de datos nuevo, sin sesiones previas ni credenciales de Spotify Developers.
- Búsqueda real: `Daft Punk Get Lucky`, tres resultados. Primer ID Spotify: `69kOkLUCkxIZYexIgSG8rq`.
- Resolución real de audio usando el mismo proveedor unificado en un runtime aislado: enlace directo obtenido.
- Petición parcial al enlace con sus cabeceras: HTTP 206, `audio/webm`, 1.024 bytes recibidos. No se descargó el tema completo.

Esto confirma acceso anónimo al catálogo Web y a una muestra de audio desde esta PC en esa fecha. No verifica reproducción completa, todas las canciones, compatibilidad del codec en Roku, acceso desde IPs cloud ni permanencia del acceso gratuito. El paquete conserva el resolvedor directo original de YouTube y excluye los servicios de conversión de sus permisos.
