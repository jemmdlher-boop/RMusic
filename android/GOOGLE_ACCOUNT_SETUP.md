# Activar la cuenta de Google en RMusic

La aplicación ya usa Android Credential Manager y Google Identity. Solo falta
asociarla a un proyecto OAuth de Google; el ID de cliente es público y no es una
contraseña.

1. Abre Google Cloud Console y crea o elige un proyecto.
2. Configura la pantalla de consentimiento OAuth con el nombre **RMusic**.
3. Crea un cliente OAuth de tipo **Android** con:
   - Paquete: `com.rmusic.player`
   - SHA-1 de la compilación de desarrollo:
     `F2:1E:C5:26:8F:77:DE:A4:88:42:E8:AA:44:2F:9D:4B:E2:68:5D:B3`
4. Crea también un cliente OAuth de tipo **Aplicación web**.
5. Copia el ID del cliente web y colócalo en `gradle.properties`:

   `GOOGLE_WEB_CLIENT_ID=000000000000-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx.apps.googleusercontent.com`

6. Compila e instala la APK. En la primera apertura aparece la bienvenida con
   **Continuar con Google** y **Ahora no**, antes de solicitar permisos de música.
   También puedes acceder después desde **Ajustes > Cuenta de Google**.

La bienvenida recuerda si iniciaste sesión o elegiste continuar sin cuenta.
Cancelar el selector de Google permite volver a intentarlo. Cerrar sesión en
Ajustes no vuelve a activar la bienvenida. Si ya había una cuenta guardada,
la actualización entra directamente a la aplicación.

Comprobación en el teléfono: con una instalación nueva, abre RMusic, cancela
una vez el selector y vuelve a pulsar **Continuar con Google**. Tras iniciar
sesión (o elegir **Ahora no**), cierra y vuelve a abrir la aplicación: debe
entrar a Inicio. No borres los datos de tu instalación habitual para probarlo,
porque también borrarías su configuración.

Para una APK de publicación hay que agregar a Google Cloud el SHA-1 del
certificado con el que se firme esa APK. RMusic no guarda el token de Google;
solo conserva nombre, correo, foto y una clave irreversible para asociar el
perfil de sincronización. Este perfil local no sustituye la validación del
token en un servidor para proteger datos privados de una cuenta.
