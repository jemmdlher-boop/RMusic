# RMusic para Roku 1.0.33

El canal muestra tus playlists al vincularlo con tu cuenta de Android: abre Conectar > Vincular cuenta y autoriza el código temporal desde Android > Ajustes > Cuenta > Vincular PC o Roku.

## Compilar e instalar

1. Instala Node.js y ejecuta npm ci.
2. Copia service-url.example.txt a channel/service-url.txt e indica la URL HTTPS privada del servicio RMusic, sin /api al final.
3. Ejecuta npm run check para validar BrightScript.
4. Crea un ZIP con el contenido de channel/ (manifest debe estar en la raíz del ZIP).
5. Instala el ZIP en la página del modo desarrollador de tu Roku.

El canal necesita un servicio compatible para catálogo y audio; vincular la cuenta no elimina esa dependencia ni evita restricciones del proveedor. Los fuentes del servicio están en el repositorio rmusic-cloud. La URL privada y los datos de la cuenta no se publican.

Consulta ../ACCOUNT-SYNC.md para los requisitos de almacenamiento persistente.
