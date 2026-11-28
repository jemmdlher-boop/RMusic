' RMusic para Roku: utilidades de interfaz (hilo de render). Colores del icono de RMusic.

function RM_C() as Object
    return {
        bg: "0x07060CFF", panel: "0x14111FFF", card: "0x1B1729FF", text: "0xFFFFFFFF", dim: "0xB4AEC4FF",
        faint: "0x7D768FFF", cyan: "0x19D9FFFF", coral: "0xFF5A3CFF", magenta: "0xFF2BD6FF", violet: "0x22123AFF",
        focus: "0x19D9FFFF", track: "0xFFFFFF33"
    }
end function

function RM_Font(size as Integer, bold = false as Boolean) as Object
    f = CreateObject("roSGNode", "Font")
    if bold then
        f.uri = "font:BoldSystemFontFile"
    else
        f.uri = "font:SystemFontFile"
    end if
    f.size = size
    return f
end function

function RM_AddLabel(parent as Object, x as Integer, y as Integer, w as Integer, size as Integer, bold as Boolean, color as String, text = "" as String) as Object
    l = parent.CreateChild("Label")
    l.translation = [x, y]
    l.width = w
    l.font = RM_Font(size, bold)
    l.color = color
    l.text = text
    l.wrap = false
    return l
end function

' Subtítulo de un elemento del catálogo para listas y tarjetas.
function RM_Subtitle(item as Object, long = false as Boolean) as String
    kind = RM_Str(item, ["type"])
    artists = RM_Str(item, ["artists"])
    if kind = "track" then
        if long and RM_Str(item, ["album"]) <> "" then return artists + "  ·  " + RM_Str(item, ["album"])
        return artists
    else if kind = "album" then
        text = "Álbum"
        if RM_Str(item, ["album_type"]) = "single" then text = "Sencillo"
        if RM_Str(item, ["album_type"]) = "ep" then text = "EP"
        if RM_Str(item, ["year"]) <> "" then text = text + " · " + RM_Str(item, ["year"])
        if artists <> "" then text = text + " · " + artists
        return text
    else if kind = "artist" then
        return "Artista"
    else if kind = "playlist" then
        if artists <> "" then return "Playlist · " + artists
        return "Playlist"
    else if kind = "userplaylist" then
        return "Tu playlist · " + artists
    end if
    return artists
end function

' Nodo de contenido de una fila/tarjeta con el elemento original en el campo `item`.
function RM_ItemNode(parent as Object, item as Object, long = false as Boolean) as Object
    node = parent.CreateChild("ContentNode")
    node.AddFields({ item: item, playing: false })
    node.title = RM_Str(item, ["name"])
    node.description = RM_Subtitle(item, long)
    cover = RM_Str(item, ["cover"])
    if cover = "" then cover = "pkg:/images/cover_placeholder.jpg"
    node.HDPosterUrl = cover
    if RM_Str(item, ["type"]) = "track" and RM_Num(item, ["duration"]) > 0 then
        node.ShortDescriptionLine2 = RM_Clock(RM_Num(item, ["duration"]))
    end if
    return node
end function

function RM_Kind(item as Object) as String
    k = RM_Str(item, ["type"])
    if k = "album" then return "ÁLBUM"
    if k = "artist" then return "ARTISTA"
    if k = "playlist" then return "PLAYLIST"
    if k = "userplaylist" then return "TU PLAYLIST"
    return "CANCIÓN"
end function

' "#RRGGBB" mezclado con negro (target 0) o blanco (255) en la proporción amount → "0xRRGGBBFF".
function RM_Mix(hex as String, target as Integer, amount as Float) as String
    if Len(hex) <> 7 then return "0x19D9FFFF"
    out = "0x"
    for i = 0 to 2
        v = Val(Mid(hex, 2 + i * 2, 2), 16)
        v = Int(v + (target - v) * amount)
        if v < 0 then v = 0
        if v > 255 then v = 255
        part = StrI(v, 16)
        if Len(part) < 2 then part = "0" + part
        out = out + UCase(part)
    end for
    return out + "FF"
end function
