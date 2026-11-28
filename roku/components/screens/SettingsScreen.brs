sub init()
    m.list = m.top.FindNode("list")
    m.help = m.top.FindNode("help")
    m.about = m.top.FindNode("about")
    m.list.ObserveField("itemSelected", "onSelected")
    m.list.ObserveField("itemFocused", "onFocused")
    info = CreateObject("roAppInfo")
    m.about.text = "RMusic " + info.GetVersion() + " para Roku. Catálogo de Spotify Web (sesión anónima) y audio de YouTube Music, pedidos directamente desde la tele, sin servidores intermedios. Letras de LRCLIB. Se puede controlar desde RMusic en el celular (misma red Wi-Fi)."
    m.ids = ["radio", "video", "dyncolor", "blur", "smooth", "cache", "library"]
    build()
end sub

function OnOff(value as Boolean) as String
    if value then return "Sí"
    return "No"
end function

sub build()
    s = RM_Settings()
    labels = [
        "Radio al terminar la cola: " + OnOff(s.radio)
        "Videoclip de fondo: " + OnOff(s.video)
        "Color dinámico: " + OnOff(s.dyncolor)
        "Desenfoque: " + OnOff(s.blur)
        "Alta fluidez: " + OnOff(s.smooth)
        "Borrar caché de sesión y coincidencias"
        "Borrar favoritos y recientes"
    ]
    content = CreateObject("roSGNode", "ContentNode")
    for each text in labels
        n = content.CreateChild("ContentNode")
        n.title = text
    end for
    focused = m.list.itemFocused
    m.list.content = content
    if focused > 0 then m.list.jumpToItem = focused
    onFocused()
end sub

sub onFocused()
    i = m.list.itemFocused
    if i < 0 then i = 0
    id = m.ids[i]
    capable = RM_CapableDevice()
    lowNote = ""
    if not capable then lowNote = Chr(10) + Chr(10) + "Esta tele es de gama básica: viene apagado para que todo vaya fluido."
    if id = "radio" then
        m.help.text = "Cuando empieza la última canción de la cola, RMusic añade canciones populares de los mismos artistas (sin repetir las que ya sonaron) para que la música no se detenga."
    else if id = "video" then
        m.help.text = "Si la canción tiene videoclip oficial, se ve detrás de la información del reproductor, sincronizado con la música. El botón Audio / Vídeo del reproductor lo apaga o lo vuelve a buscar." + Chr(10) + Chr(10) + "Usa más red y procesador (video de hasta 1080p)." + lowNote
    else if id = "dyncolor" then
        m.help.text = "El fondo y los acentos del reproductor toman el color de la portada (el que calcula Spotify para cada álbum)."
    else if id = "blur" then
        m.help.text = "Fondo ambiental con la portada desenfocada detrás del reproductor. Es ligero: la tele solo amplía una versión diminuta de la portada."
    else if id = "smooth" then
        m.help.text = "Animaciones y transiciones completas (entrada, tarjetas que crecen con el foco, fundidos). Apágalo si la tele va lenta: quedan transiciones mínimas." + lowNote
    else if id = "cache" then
        m.help.text = "Vuelve a abrir la sesión anónima de Spotify, pide un visitorData nuevo a YouTube y olvida las coincidencias guardadas. Úsalo si Inicio o la reproducción dejan de funcionar."
    else
        m.help.text = "Elimina tus favoritos y la fila de recientes de esta tele."
    end if
end sub

sub onSelected()
    id = m.ids[m.list.itemSelected]
    s = RM_Settings()
    if id = "radio" or id = "video" or id = "dyncolor" or id = "blur" or id = "smooth" then
        RM_SaveSetting(id, not s[id])
        m.top.action = { type: "settingsChanged", id: id }
    else if id = "cache" then
        RM_ClearCache()
        m.top.action = { type: "toast", text: "Caché borrada. La próxima petición abre una sesión nueva." }
        return
    else if id = "library" then
        m.top.action = { type: "confirm", id: "clear_library", title: "¿Borrar favoritos y recientes de esta tele?", yes: "Borrar" }
        return
    end if
    build()
end sub

sub onFocusIn()
    m.list.SetFocus(true)
end sub
