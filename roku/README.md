# RMusic para Roku TV

Canal de Roku (BrightScript + SceneGraph) con las mismas funciones que RMusic para Android y el
mismo motor propio, **sin servidores ni proxys**: la tele habla directamente con

- **Spotify Web** (sesión anónima del reproductor web) para el catálogo: Inicio, búsqueda,
  álbumes, artistas, playlists y portadas;
- **YouTube Music / YouTube** (cliente VISIONOS) para el audio y los videoclips;
- **LRCLIB** para las letras sincronizadas.

## Funciones

| Pantalla | Qué hace |
| --- | --- |
| Splash | Animación del icono de RMusic (anillo cian→coral→magenta, “R”, punto de reproducción) mientras se abre la sesión de Spotify y el `visitorData` de YouTube. |
| Inicio | Escaparate grande con el elemento enfocado (portada, fondo desenfocado con su color, título, artista) y debajo las secciones de Spotify y “Escuchado recientemente”. |
| Buscar | Teclado en pantalla (o búsqueda por voz del control) y categorías: Todo, Canciones, Álbumes, Artistas, Playlists. |
| Detalle | Álbum, playlist o artista (populares y discografía). Reproducir, aleatorio y guardar en Favoritos. |
| Reproductor | Portada grande, título, artista, álbum, barra de progreso, pausa / anterior / siguiente / ±10 s, aleatorio, repetir (todo / una), favorito, letra sincronizada, cola y botón **Audio / Vídeo**. Si la canción tiene videoclip oficial, se ve detrás de la información (Arriba oculta la información). |
| Cola | La lista que suena; OK salta a una canción, `*` la quita o la guarda. Se guarda en la tele: al volver, Inicio ofrece “Seguir escuchando” en la misma canción y segundo. Al empezar la última canción, la **radio** añade canciones populares de los mismos artistas (se apaga en Ajustes). |
| Biblioteca | Tus playlists (crear con “Nueva playlist”, añadir canciones con `*` → “Añadir a playlist…”, quitar o borrar) y tus favoritos. Todo se guarda en el registro de la tele (32 KB en la JVC). |
| Ajustes | Videoclip de fondo, Color dinámico, Desenfoque, Alta fluidez, borrar la caché del motor, borrar favoritos y recientes. |

No hay descargas (Roku no tiene almacenamiento para el usuario).

### Control remoto

- **Flechas / OK**: moverse y elegir. **Izquierda** desde el contenido abre el menú lateral.
- **Atrás**: volver; desde el menú lateral pregunta si quieres salir.
- **Reproducir/Pausa**, **Retroceso** y **Avance** (±10 s) funcionan en cualquier pantalla.
- **`*` (opciones)**: en una canción abre sus opciones (reproducir a continuación, añadir a la
  cola, favorito, ir al álbum o al artista); en las demás pantallas abre el reproductor.

## Instalar en la tele (modo desarrollador)

### 1. Activar el modo desarrollador (una sola vez)

1. Con la tele encendida, pulsa en el control: **Inicio ×3, Arriba ×2, Derecha, Izquierda,
   Derecha, Izquierda, Derecha**.
2. Aparece la pantalla *Developer Settings*. Anota la **IP** que muestra (por ejemplo
   `http://192.168.1.50`).
3. Elige **Enable installer and restart**, acepta el acuerdo y escribe una **contraseña** de
   desarrollador (la eliges tú; el usuario siempre es `rokudev`). La tele se reinicia.

> La IP también aparece en **Ajustes → Red → Acerca de**.

### 2. Crear el paquete

En PowerShell, dentro de esta carpeta:

```powershell
powershell -ExecutionPolicy Bypass -File .\empaquetar.ps1
```

Genera `out\RMusic-Roku.zip`.

### 3. Instalar

**Opción A, navegador:** abre `http://IP-DE-LA-TELE` en la PC, entra con `rokudev` y tu
contraseña, pulsa **Upload**, elige `out\RMusic-Roku.zip` y luego **Install**.

**Opción B, script:** empaqueta e instala en un paso (pide la contraseña al momento y no la guarda):

```powershell
powershell -ExecutionPolicy Bypass -File .\empaquetar.ps1 -Instalar -Ip 192.168.1.50
```

El canal aparece como **RMusic** en la pantalla de inicio de la tele. Un canal de desarrollador
solo puede haber uno instalado a la vez; volver a instalar lo reemplaza.

### Ajustes visuales (guardados en la tele)

| Ajuste | Por defecto | Qué hace |
| --- | --- | --- |
| Videoclip de fondo | Sí, salvo teles de gama básica | Busca el videoclip oficial (canal del artista o VEVO, “video oficial”, duración parecida) y lo muestra detrás de la información con un fundido de 2,5 s. |
| Color dinámico | Sí | Fondo y acentos del reproductor con el color de la portada (el que Spotify calcula por álbum). |
| Desenfoque | Sí | Fondo con la portada desenfocada (una versión de 24 px ampliada: no cuesta nada). |
| Alta fluidez | Sí, salvo teles de gama básica | Animaciones completas; apagado deja transiciones mínimas. |

“Gama básica” = Roku con gráficos DirectFB o pantalla de menos de 720p: el video en segundo
plano y las animaciones son lo único pesado, así que ahí vienen apagados.

Roku no puede reproducir a la vez el nodo Audio y un nodo Video, así que en modo Vídeo el clip
y el audio de la canción se juntan en un manifiesto DASH local y los reproduce el nodo Video
(sincronizados por construcción). Si el clip no arranca en 20 s, vuelve el audio en el mismo punto.
El clip llena la pantalla: se amplía según su proporción y, si las tres capturas automáticas de YouTube (JPEG, 25/50/75 %) muestran franjas de cine simétricas, también se recortan (decodificador JPEG mínimo en `components/engine/Letterbox.brs`; Roku no deja leer los cuadros del video). En modo Vídeo, **Abajo** alterna Pantalla completa / Recorte de cine / Original. La letra solo se muestra en la vista con portada.

### Control desde el celular

RMusic en el celular encuentra la tele por SSDP y la controla por ECP (puerto 8060), solo dentro
de la red de la casa: `POST /launch/dev?rmusic_cmd=…` si el canal está cerrado o
`POST /input?rmusic_cmd=…` si está abierto (`load` con `ids`, `index`, `position_ms`; `toggle`,
`pause`, `resume`, `next`, `previous`, `seek`, `stop`; siempre `reply`). La tele avisa al celular
con `POST {reply}/api/tv-state` y lleva la cola sola. `reply` solo se acepta si es una dirección
de la red local. Funciona incluso con *Control por apps móviles → Acceso a la red* en *Limitado* (probado).

Prueba desde la PC (cambia la IP):

```powershell
curl.exe -X POST "http://192.168.1.50:8060/input?rmusic_cmd=load&ids=3n3Ppam7vgaVa1iaRUc9Lp&index=0&position_ms=0&reply=http%3A%2F%2F192.168.1.20%3A8766%2Frmusic-connect"
```

## Cómo funciona el motor (sin servidores)

Es un port directo del motor Kotlin de Android (`app/src/main/java/com/rmusic/player/engine/`):

- `components/engine/Spotify.brs`: abre `open.spotify.com` (lee `clientVersion` de
  `appServerConfig` y la cookie `sp_t`), pide el token con TOTP v61 (HMAC-SHA1 con `roHMAC`),
  el `clienttoken`, y hace las consultas GraphQL persistidas de `pathfinder/v2/query` con los
  mismos hashes. Envía `Accept-Language` según el idioma de la tele y la zona horaria de la tele.
- `components/engine/YouTube.brs`: busca la grabación en YouTube Music (filtro de canciones) y
  la elige por título, artista y duración; pide el enlace al cliente **VISIONOS** (versión 0.1,
  `X-YouTube-Client-Name: 101`) con `visitorData`. Prefiere **AAC itag 140** (el nodo Audio de
  Roku lo reproduce); respaldo **ANDROID 20.10.38 itag 18**.
- **Reproducción (probado en una JVC Roku TV, Roku OS 16):** el nodo Audio de Roku rechaza el AAC
  de YouTube (es MP4 fragmentado) y el reproductor no abre URLs `tmp:/`. Por eso
  `components/tasks/PrepareTask.brs` escribe un manifiesto DASH solo de audio y
  `components/tasks/LocalServer.brs` lo entrega desde un mini servidor HTTP **dentro de la tele**
  (`127.0.0.1:8899`); el nodo Video (oculto) lo reproduce y pide el audio a YouTube en segmentos con
  rango acotado. Respaldo: itag 18 de ANDROID (MP4 normal). La siguiente canción se deja preparada.
- `components/engine/MusicVideo.brs`: búsqueda del videoclip oficial (port de `MusicVideoFinder`)
  y manifiesto DASH local con la imagen del clip (H.264 itag 137/136/135, máximo 1080p) y el audio
  AAC de la canción, con rangos acotados.
- `components/RemoteLogic.brs` y `components/tasks/NotifyTask.brs`: control desde el celular.
- Registro de la tele (`roRegistrySection "RMusic"`, ~16 KB): sesión de Spotify, `visitorData`,
  coincidencias de YouTube (con tope), favoritos (hasta 60), recientes y ajustes.

## Verificación desde la PC

- `python tools/verificar_red.py`: reproduce con Python las mismas peticiones que hace el canal
  (sesión, Inicio, búsqueda, álbum, artista, playlist, coincidencia, enlace VISIONOS, descarga
  completa por rangos de 1 MB, video H.264, respaldo itag 18 y LRCLIB).
- `tools/prueba_videoclip.brs`: búsqueda de videoclips oficiales y manifiesto DASH (mismo comando
  que la prueba del motor, añadiendo `components/engine/MusicVideo.brs`).
- `tools/prueba_motor.brs`: ejecuta **el código BrightScript del canal** contra la red real con el
  simulador [brs-node](https://www.npmjs.com/package/brs-node):

  ```powershell
  npx brs-cli components/engine/Util.brs components/engine/Http.brs components/engine/Store.brs components/engine/Spotify.brs components/engine/YouTube.brs components/engine/Lyrics.brs tools/prueba_motor.brs
  ```

- `python tools/generar_imagenes.py` (necesita Pillow) vuelve a generar póster, splash, logo,
  iconos y marcos de foco.
- `bsconfig.json` permite validar el proyecto con [BrighterScript](https://www.npmjs.com/package/brighterscript)
  (`npx bsc`).

## Estructura

```
manifest                 Nombre, versión, póster y splash del canal (FHD 1920×1080)
source/main.brs          Punto de entrada
components/MainScene.*   Menú lateral, pila de pantallas, opciones y avisos
components/PlayerLogic.brs  Cola, nodo Audio, precarga y reintentos
components/screens/      Splash, Inicio, Buscar, Detalle, Lista (Favoritos/Cola), Ajustes, Reproductor
components/items/        Tarjeta de Inicio, fila de lista, elemento del menú
components/common/       Utilidades de interfaz, fila de botones, menú de opciones
components/engine/       Motor: Spotify, YouTube, LRCLIB, HTTP, registro
components/tasks/        Tareas en segundo plano (EngineTask, PrepareTask)
images/                  Póster, splash, logo, fondo, iconos (generados)
tools/                   Verificación de red, prueba del motor, generador de imágenes
empaquetar.ps1           Crea out\RMusic-Roku.zip y, opcionalmente, lo instala
```
