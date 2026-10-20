# RMusic para Windows 2.2.0

La cuenta se vincula desde Ajustes > Vincular cuenta. Introduce el código temporal en Android > Ajustes > Cuenta > Vincular PC o Roku. No es necesario escribir tu contraseña de Google en la PC.

## Compilar

Instala Node.js y Go compatibles con backend/go.mod. Ejecuta npm ci, configura src/cloud-config.js a partir del ejemplo y ejecuta npm run dist. Electron Builder genera el instalador y la versión portable en dist/. El motor se compila desde backend/; se incluyen sus fuentes y licencia.

La URL privada del servicio y las sesiones no se publican. Conserva esa configuración fuera del repositorio. Consulta ../ACCOUNT-SYNC.md para los requisitos de persistencia y límites de la sincronización.
