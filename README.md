# RMusic · Spotify Web + YouTube Music

Extensión unificada 0.2.0 para el motor de RMusic. Integra los proveedores locales `spotify-web` 1.10.2 y `ytmusic-spotiflac` 2.4.1; atribuciones y licencia en NOTICE y vendor/LICENSE.

Spotify Web aporta búsquedas, inicio, artistas, álbumes, playlists, portadas e ISRC. YouTube Music busca por título y artista, valida duración y usa resolución y transferencia directa. El catálogo conserva el ID de Spotify entre peticiones y procesos independientes.

## Aplicación Android

El código Android está en [`android/`](android/README.md) (versión 1.6.2). Ya no usa la extensión ni un
backend: trae su propio motor en Kotlin (Spotify Web para el catálogo y YouTube para el audio), sin
servidores ni cuentas. Incluye un actualizador propio para copias instaladas fuera de Google Play y la
configuración de firma y R8 para publicar. La app se descarga gratis desde el sitio público
https://jemmdlher-boop.github.io/RMusic/ (código del sitio y APK en
[jemmdlher-boop.github.io](https://github.com/jemmdlher-boop/jemmdlher-boop.github.io)).

Abre `android/` en Android Studio para compilar. El keystore y sus contraseñas nunca se suben: van en
`android/keystore.properties` (ignorado) o en variables de entorno.

## Canal para Roku

El canal está en [`roku/`](roku/README.md). Es independiente: lleva su propio motor en BrightScript y se
empaqueta con `roku/empaquetar.ps1` para instalarlo en modo desarrollador.

> Las secciones siguientes describen la extensión `.sflx` y el puente anterior; se conservan como
> referencia histórica.

## Configuración de la extensión

Importa `rmusic-spotify-youtube.sflx` en el administrador de extensiones. Ya no se usan Client ID, Client Secret ni Spotify Developers: elimina esos ajustes de la versión 0.1.0 si los configuraste. Usa la sesión Web interna de Spotify, que puede requerir verificación o dejar de funcionar si cambia el servicio. No se garantiza acceso gratuito permanente.

Se ejecuta en el backend propio de RMusic. La entrada de audio utiliza el resolvedor directo de firmas YouTube del proveedor original; no llama a los fallbacks Cobalt/yt1d. El manifiesto tampoco permite sus dominios ni proveedores externos de PO tokens. Los fuentes originales se conservan para auditoría y atribución. El PO token manual es opcional; no se genera ni se obtiene de un tercero.

## Roku y Cloud

Copia el paquete en `RMusic-Roku-Nuevo/vendor/extensions`. Selecciona `RMUSIC_METADATA_PROVIDER=rmusic-spotify-youtube` para usar el catálogo unificado. El puente prioriza el proveedor del mismo origen para resolver audio. El parche `integration/bridge.patch` conserva la identidad Spotify en reproducción. La preparación Cloud existente copia los paquetes de esa carpeta; hay que reconstruir y desplegar para actualizar el servicio.

El puente puede seguir usando otros proveedores como fallback general. La extensión solo usa Spotify Web, YouTube y enriquecimiento opcional Deezer heredado. La configuración activa del servicio no se modifica automáticamente.

## Desarrollo y comprobaciones

`./build.ps1` genera el JavaScript y empaqueta los proveedores aislados con el adaptador, licencia y NOTICE. `npm test` verifica identidad, emparejamiento, rechazo de coincidencias incorrectas, configuración sin credenciales y registro. Los tests usan respuestas simuladas. Consulta VALIDATION.md para la comprobación con el motor real.

Las APIs internas cambian. La reproducción puede fallar por verificación del proveedor, restricciones de IP, enlaces temporales o formatos incompatibles con Roku. La integración no evita esos requisitos.

## Cuentas entre dispositivos

Android 1.5.0, Windows 2.2.0 y Roku 1.0.33 incorporan playlists de cuenta. Consulta [ACCOUNT-SYNC.md](ACCOUNT-SYNC.md) y los fuentes en [pc/](pc/README.md) y [roku/](roku/README.md). La validación física con la cuenta del usuario sigue pendiente.
