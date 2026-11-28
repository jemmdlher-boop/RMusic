# RMusic: protección, distribución privada y actualizaciones

Este documento explica qué se aplicó, sus límites y cómo compilar, firmar, publicar y administrar RMusic para Android.

---

## 1. Qué medidas se aplicaron y qué límites tienen

### En la APK de publicación (`app/build.gradle.kts` y `app/proguard-rules.pro`)

| Medida | Efecto |
|---|---|
| R8 con `isMinifyEnabled` e `isShrinkResources` | Elimina el código y los recursos sin uso y ofusca los nombres de clases, métodos y campos. |
| `-repackageclasses ''` y `-allowaccessmodification` | Agrupa todas las clases ofuscadas en un paquete anónimo, así la estructura `engine/`, `playback/`… ya no se ve. |
| `-renamesourcefileattribute ''` | Quita los nombres de archivo `.kt` de las trazas. Para leer un fallo, usa `app/build/outputs/mapping/release/mapping.txt`. |
| `-assumenosideeffects` sobre `Log.v/d/i/w` | Quita de la APK los registros de diagnóstico, que incluían enlaces, IDs de video y títulos. Solo se conserva `Log.e`. |
| `isDebuggable = false` y `isJniDebuggable = false` | No se puede conectar un depurador a la app instalada. El servidor además rechaza las APK depurables. |
| `ndk.debugSymbolLevel = "NONE"` y `vcsInfo` desactivado | Sin símbolos nativos ni datos del repositorio dentro de la APK. |
| `dependenciesInfo` desactivado y exclusión de `META-INF/*.version` y `DebugProbesKt.bin` | Menos metadatos sobre las bibliotecas usadas. |
| Firma v2 + v3 con keystore propio | Android rechaza cualquier actualización firmada con otra clave. |
| Claves fuera del código | El keystore y sus contraseñas se leen de `keystore.properties` (en `.gitignore`) o de variables de entorno. |

Comprobado en una APK de prueba firmada con una clave temporal: apksigner verificó las firmas v2 y v3, el manifiesto no es depurable, no quedan nombres de clase legibles como `SpotifyWeb` o `UpdateClient` y los textos de `Log.i/w` ya no aparecen.

**Límites, con honestidad:**
- **Una APK siempre se puede analizar y copiar.** La ofuscación hace más lento y caro entenderla o modificarla, pero no lo impide. Herramientas como jadx o apktool la abren igual.
- El valor TOTP del reproductor web que usa `SpotifyWeb.kt` sigue dentro de la app (ofuscado con XOR). No es una clave tuya: es público y sale del propio reproductor web. Ningún dato que deba ser secreto puede vivir en una APK.
- El `AndroidManifest.xml` mantiene `usesCleartextTraffic="true"` porque RMusic Connect habla HTTP con la laptop y el Roku en la red local. El actualizador exige HTTPS en su propio código, independientemente de ese ajuste.
- `Log.e` se conserva para diagnosticar errores graves. Uno de ellos (`MusicService`) registra la URI que falló.

### En la distribución (sitio y servidor)

- Solo las cuentas creadas con una **invitación de un solo uso** pueden descargar.
- Cada descarga usa un **enlace firmado con HMAC-SHA256, personal** (ligado al usuario) **y que caduca en 5 minutos** (`DOWNLOAD_LINK_TTL`). Si se cambia el usuario, la versión o la fecha, el enlace deja de valer. Si la cuenta se desactiva, sus enlaces y sus sesiones de la app dejan de funcionar al instante.
- Las APK y la base de datos viven en `DATA_DIR`, **fuera de la carpeta pública**. El servidor solo sirve archivos estáticos desde `public/` y nunca lista carpetas.
- No hay botones ni funciones para compartir la APK, ni en el sitio ni en la app. El enlace se usa directamente y no se muestra.
- Cookies `HttpOnly`, `SameSite=Strict` y `Secure` (prefijo `__Host-` con HTTPS), una cabecera propia contra CSRF, CSP estricta sin scripts en línea, HSTS, límite de intentos de acceso, contraseñas con scrypt y registro de auditoría.

**Límite:** esto **reduce** la distribución no autorizada, pero **no impide** que alguien con acceso copie la APK ya descargada y se la pase a otra persona. Lo que sí controlas es quién descarga y quién recibe actualizaciones: con «Desactivar» en el panel, esa persona deja de recibirlas.

### En la app (actualizaciones)

`app/src/main/java/com/rmusic/player/update/`:
- `UpdateClient.kt`: consulta `GET /api/app/latest` por HTTPS una vez por arranque en frío. Si encuentra una versión nueva, la descarga con un enlace firmado y verifica que **el SHA-256 coincida con el publicado**, que **el paquete sea `com.rmusic.player`**, que **el versionCode sea el anunciado y mayor que el actual** y que **el certificado de firma coincida con el de la app instalada**. Después se la entrega a `PackageInstaller`.
- `UpdateDialog.kt`: un aviso con la versión, el tamaño, la fecha y las novedades, y los botones **«Actualizar»** y **«Recordar más tarde»** (pospone esa versión 24 h). Muestra el progreso de la descarga y los errores con un botón para reintentar. Antes de pedir el permiso explica qué es **«Instalar apps desconocidas»** y continúa sola al volver de Ajustes.
- `UpdateInstallReceiver.kt`: recibe el resultado del instalador del sistema. Android siempre pide confirmar la instalación.
- La primera vez, la app pide el correo y la contraseña de la cuenta y los cambia por un **token revocable de dispositivo**. La contraseña no se guarda. El token vive en `noBackupFilesDir`, así que las copias de seguridad no lo llevan a otro teléfono.
- Si la app se instaló desde **Google Play**, el actualizador propio se desactiva solo. Una versión para Play debe usar **Play In-App Updates** (`com.google.android.play:app-update-ktx`) y quitar el permiso `REQUEST_INSTALL_PACKAGES`, porque Play no permite que una app se actualice a sí misma.
- Si `RMUSIC_UPDATE_URL` está vacía, como ahora, el actualizador no hace nada. Así no cambia nada hasta que el servidor exista.

> **Importante, primera instalación firmada:** si tu teléfono tiene una RMusic instalada desde Android Studio (firma de depuración), Android no dejará actualizarla con la APK firmada con tu keystore. Hay que desinstalarla una vez, lo que borra sus datos de la app (las canciones en Música/RMusic se conservan), e instalar la versión firmada. Desde ahí, todas las actualizaciones funcionan solas.

---

## 2. Crear el keystore de publicación (una sola vez)

Guárdalo **fuera** de la carpeta del proyecto y haz al menos dos copias de seguridad (por ejemplo, en un USB y en un gestor de contraseñas). **Si lo pierdes, no podrás volver a actualizar RMusic en los teléfonos que ya la tienen.**

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\claves"
```
```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore "$env:USERPROFILE\claves\rmusic-release.jks" -alias rmusic -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=RMusic"
```

`keytool` te pedirá la contraseña: escríbela tú, no la guardes en ningún archivo del proyecto.

Luego copia `keystore.properties.example` como `keystore.properties` en la raíz del proyecto Android (ya está en `.gitignore`) y rellénalo. Si prefieres no escribir las contraseñas en un archivo, define las variables de entorno `RMUSIC_KEYSTORE_PATH`, `RMUSIC_KEYSTORE_PASSWORD`, `RMUSIC_KEY_ALIAS` y `RMUSIC_KEY_PASSWORD` en la sesión de PowerShell antes de compilar.

## 3. Compilar y firmar una versión

1. En `gradle.properties`, sube **`RMUSIC_VERSION_CODE`** (siempre mayor que el anterior) y ajusta `RMUSIC_VERSION_NAME`.
2. La primera vez, añade la dirección del servidor (no es secreta) en `gradle.properties`:
   `RMUSIC_UPDATE_URL=https://tu-dominio`
3. Compila:
```powershell
.\gradlew.bat :app:assembleRelease
```
4. Comprueba la firma y anota la huella SHA-256 del certificado:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs app\build\outputs\apk\release\app-release.apk
```
5. Guarda en privado `app\build\outputs\mapping\release\mapping.txt` de esa versión: sirve para leer las trazas de fallos ofuscadas.

Si Gradle avisa de que la APK saldrá **SIN FIRMAR**, no encontró `keystore.properties` ni las variables de entorno.

## 4. Poner en marcha el servidor

Requisitos: **Node.js 22.13 o superior** (usa `node:sqlite`, integrado). No tiene dependencias de npm.

```powershell
cd sitio-web
```
```powershell
Copy-Item .env.example .env
```

Edita `.env`:
- `PUBLIC_URL`: la dirección HTTPS pública, la misma que `RMUSIC_UPDATE_URL`.
- `DATA_DIR`: una carpeta privada con copia de seguridad (base de datos + APK).
- `DOWNLOAD_SECRET`: 48 bytes aleatorios. Si lo dejas vacío, se genera uno en `DATA_DIR/.download-secret`.
- `EXPECTED_SIGNER_SHA256`: la huella del paso 3.4. Si lo dejas vacío, se fija con la primera APK que subas.
- `TRUST_PROXY=1` si va detrás de Caddy, Nginx o Cloudflare.

Crea el administrador (pide los datos por consola y no guarda nada en el código):
```powershell
npm run create-admin
```
Arranca:
```powershell
npm start
```

**HTTPS es obligatorio en producción** (la app rechaza HTTP). Lo normal es poner un proxy inverso delante. Con Caddy, por ejemplo, basta un `Caddyfile` con `tu-dominio { reverse_proxy 127.0.0.1:8080 }`, que obtiene el certificado solo. También hay un `Dockerfile` (datos en el volumen `/data`).

Prueba automática (37 comprobaciones; usa una carpeta temporal y no toca tus datos):
```powershell
npm test -- ..\app\build\outputs\apk\release\app-release.apk ..\app\build\outputs\apk\debug\app-debug.apk
```

## 5. Administrar

Entra en `https://tu-dominio/entrar.html` con la cuenta de administrador y abre **Administrar**:

- **Versiones:** arrastra la APK de publicación. El servidor valida el tipo, el tamaño (`MAX_APK_MB`), el nombre `.apk` sin rutas, que sea una APK real con firma v2/v3, el paquete `com.rmusic.player`, que no sea depurable ni use el certificado de depuración, que el versionCode sea mayor y que la firma coincida con la registrada. La versión queda como **borrador**: escribe las notas y pulsa **Publicar**. Desde ese momento, las apps instaladas muestran el aviso al abrirse. **Retirar** la oculta y **Eliminar** borra también la APK.
- **Invitaciones:** crea un enlace de un solo uso (de 1 a 30 días) y entrégalo en privado. El código va en el fragmento `#codigo=…` y no llega a los registros del servidor. En la base de datos solo se guarda su hash.
- **Usuarios:** activa o desactiva cuentas, cambia el rol y cierra las sesiones de la app en sus teléfonos.
- **Reseñas:** muestra, oculta, responde en público o elimina. Con `REVIEWS_NEED_APPROVAL=1`, las reseñas nuevas esperan tu aprobación. Cada usuario tiene una reseña, que puede editar o borrar.

## 6. Ciclo de una actualización

1. Sube `RMUSIC_VERSION_CODE` y compila con `assembleRelease` (paso 3).
2. Sube la APK en **Versiones**, escribe las novedades y pulsa **Publicar**.
3. Al abrir RMusic, cada teléfono ve el aviso con «Actualizar» y «Recordar más tarde». Luego descarga con progreso, verifica el SHA-256 y la firma, y abre el instalador de Android.

## 7. Copias de seguridad

- El **keystore** y sus contraseñas: imprescindibles.
- La carpeta `DATA_DIR` completa (`rmusic.db`, `apks/`, `.download-secret`).
- El `mapping.txt` de cada versión publicada.
