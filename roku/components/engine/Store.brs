' RMusic para Roku: datos guardados en el registro de la tele (roRegistrySection).
' El registro de un canal es pequeño (unos 16 KB), así que todo se guarda compacto y con tope:
' sesión de Spotify, visitorData de YouTube, coincidencias, favoritos, recientes y ajustes.

function RM_Section() as Object
    return CreateObject("roRegistrySection", "RMusic")
end function

function RM_RegRead(key as String) as String
    sec = RM_Section()
    if sec.Exists(key) then return sec.Read(key)
    return ""
end function

function RM_RegReadJson(key as String) as Dynamic
    raw = RM_RegRead(key)
    if raw = "" then return invalid
    return ParseJson(raw)
end function

function RM_RegWrite(key as String, value as String) as Boolean
    sec = RM_Section()
    ok = sec.Write(key, value)
    if ok then ok = sec.Flush()
    if not ok and key <> "yt_matches" then
        ' Sin espacio: la caché de coincidencias es lo primero que se sacrifica.
        sec.Delete("yt_matches")
        ok = sec.Write(key, value)
        if ok then ok = sec.Flush()
    end if
    return ok
end function

function RM_RegDelete(key as String) as Void
    sec = RM_Section()
    sec.Delete(key)
    sec.Flush()
end function

' ---------------------------------------------------------------- ajustes

function RM_Settings() as Object
    s = RM_RegReadJson("settings")
    if not RM_IsAA(s) then s = {}
    if not RM_IsStr(s.audio) then s.audio = "bloques"
    ' Valores por defecto: lo barato siempre activado; lo pesado (video en segundo plano y
    ' animaciones completas) solo en teles con gráficos OpenGL. Las de gama baja usan DirectFB.
    if not RM_IsBool(s.dyncolor) then s.dyncolor = true
    if not RM_IsBool(s.blur) then s.blur = true
    capable = RM_CapableDevice()
    if not RM_IsBool(s.smooth) then s.smooth = capable
    if not RM_IsBool(s.video) then s.video = capable
    if not RM_IsBool(s.radio) then s.radio = true
    return s
end function

function RM_CapableDevice() as Boolean
    di = CreateObject("roDeviceInfo")
    if di.GetGraphicsPlatform() = "directfb" then return false
    return di.GetDisplaySize().h >= 720
end function

function RM_SaveSetting(name as String, value as Dynamic) as Void
    s = RM_Settings()
    s[name] = value
    RM_RegWrite("settings", FormatJson(s))
end function

' ---------------------------------------------------------------- canciones compactas

' Solo lo necesario para volver a mostrar y reproducir un elemento.
function RM_Compact(item as Object) as Object
    c = { t: RM_Str(item, ["type"]), i: RM_Str(item, ["id"]), n: Left(RM_Str(item, ["name"]), 90) }
    if RM_Str(item, ["artists"]) <> "" then c.a = Left(RM_Str(item, ["artists"]), 80)
    cover = RM_Str(item, ["cover"])
    imageRe = CreateObject("roRegex", "^https://i\.scdn\.co/image/([0-9a-f]{40})$", "")
    m = imageRe.Match(cover)
    if m.Count() > 1 then
        c.c = m[1]
    else if cover <> "" then
        c.c = cover
    end if
    if c.t = "track" then
        c.d = Int(RM_Num(item, ["duration"]))
        if RM_Str(item, ["album"]) <> "" then c.al = Left(RM_Str(item, ["album"]), 70)
        if RM_Str(item, ["album_id"]) <> "" then c.ai = RM_Str(item, ["album_id"])
        if RM_Str(item, ["artist_id"]) <> "" then c.ri = RM_Str(item, ["artist_id"])
        if RM_Str(item, ["color"]) <> "" then c.co = RM_Str(item, ["color"])
    end if
    return c
end function

function RM_Expand(c as Object) as Object
    cover = RM_Str(c, ["c"])
    if Len(cover) = 40 then cover = "https://i.scdn.co/image/" + cover
    return {
        type: RM_Str(c, ["t"]), id: RM_Str(c, ["i"]), name: RM_Str(c, ["n"]), artists: RM_Str(c, ["a"]),
        cover: cover, duration: RM_Num(c, ["d"]), album: RM_Str(c, ["al"]), album_id: RM_Str(c, ["ai"]),
        artist_id: RM_Str(c, ["ri"]), color: RM_Str(c, ["co"])
    }
end function

function RM_LoadList(key as String) as Object
    raw = RM_RegReadJson(key)
    out = []
    if RM_IsArr(raw) then
        for each c in raw
            if RM_IsAA(c) and RM_Str(c, ["n"]) <> "" then out.Push(RM_Expand(c))
        end for
    end if
    return out
end function

function RM_SaveList(key as String, items as Object, limit as Integer) as Boolean
    packed = []
    for each item in items
        if packed.Count() < limit then packed.Push(RM_Compact(item))
    end for
    return RM_RegWrite(key, FormatJson(packed))
end function

' ---------------------------------------------------------------- favoritos y recientes

function RM_Favorites() as Object
    return RM_LoadList("favs")
end function

function RM_IsFavorite(item as Dynamic) as Boolean
    if not RM_IsAA(item) then return false
    for each f in RM_Favorites()
        if f.id = RM_Str(item, ["id"]) and f.type = RM_Str(item, ["type"]) then return true
    end for
    return false
end function

' Guarda o quita; devuelve si quedó guardado.
function RM_ToggleFavorite(item as Object) as Boolean
    list = RM_Favorites()
    kept = []
    found = false
    for each f in list
        if f.id = RM_Str(item, ["id"]) and f.type = RM_Str(item, ["type"]) then
            found = true
        else
            kept.Push(f)
        end if
    end for
    if not found then kept.Unshift(item)
    RM_SaveList("favs", kept, 60)
    return not found
end function

function RM_AddRecent(track as Object) as Void
    ' Sin nombre todavía (cola del celular cuyos datos aún no llegan): se añade cuando lleguen.
    if RM_Str(track, ["name"]) = "" or RM_Str(track, ["source"]) = "file" then return
    list = [track]
    for each r in RM_LoadList("recent")
        if r.id <> RM_Str(track, ["id"]) then list.Push(r)
    end for
    RM_SaveList("recent", list, 12)
end function

function RM_ClearCache() as Void
    sec = RM_Section()
    for each key in ["sp_session", "yt_visitor", "yt_matches"]
        sec.Delete(key)
    end for
    sec.Flush()
end function

' ---------------------------------------------------------------- cola guardada ("Seguir escuchando")

' Guarda hasta 30 canciones alrededor de la actual (el registro de la tele es pequeño), el índice
' y el segundo en el que iba. Las canciones del teléfono no se guardan (sus enlaces caducan).
function RM_SaveQueue(queue as Object, index as Integer, position as Dynamic) as Void
    first = index - 5
    if first < 0 then first = 0
    items = []
    newIndex = -1
    for i = first to queue.Count() - 1
        t = queue[i]
        if items.Count() < 30 and RM_Str(t, ["source"]) <> "file" and RM_Str(t, ["name"]) <> "" then
            if i = index then newIndex = items.Count()
            items.Push(RM_Compact(t))
        end if
    end for
    if items.Count() = 0 or newIndex < 0 then return
    RM_RegWrite("queue", FormatJson({ items: items, index: newIndex, position: Int(position), at: RM_Now() }))
end function

' { tracks, index, position } o invalid.
function RM_LoadQueue() as Dynamic
    data = RM_RegReadJson("queue")
    if not RM_IsAA(data) then return invalid
    tracks = []
    for each c in RM_Arr(data, ["items"])
        if RM_IsAA(c) and RM_Str(c, ["n"]) <> "" then tracks.Push(RM_Expand(c))
    end for
    if tracks.Count() = 0 then return invalid
    index = Int(RM_Num(data, ["index"]))
    if index < 0 or index >= tracks.Count() then index = 0
    return { tracks: tracks, index: index, position: RM_Num(data, ["position"]) }
end function

' ---------------------------------------------------------------- playlists propias (Biblioteca)

' [{ id, name, tracks: [canciones compactas] }] en la clave "pl" del registro.
function RM_Playlists() as Object
    raw = RM_RegReadJson("pl")
    out = []
    if RM_IsArr(raw) then
        for each p in raw
            if RM_IsAA(p) and RM_Str(p, ["n"]) <> "" then
                tracks = []
                for each c in RM_Arr(p, ["t"])
                    if RM_IsAA(c) then tracks.Push(RM_Expand(c))
                end for
                out.Push({ id: RM_Str(p, ["i"]), name: RM_Str(p, ["n"]), tracks: tracks })
            end if
        end for
    end if
    return out
end function

function RM_SavePlaylists(list as Object) as Boolean
    packed = []
    for each p in list
        tracks = []
        for each t in p.tracks
            c = RM_Compact(t)
            ' En las playlists no hace falta el álbum: se ahorra espacio del registro.
            c.Delete("al")
            tracks.Push(c)
        end for
        packed.Push({ i: p.id, n: Left(p.name, 40), t: tracks })
    end for
    return RM_RegWrite("pl", FormatJson(packed))
end function

function RM_PlaylistById(id as String) as Dynamic
    for each p in RM_Playlists()
        if p.id = id then return p
    end for
    return invalid
end function

' Crea una playlist (opcionalmente con una primera canción) y devuelve su id, o "" si no cupo.
function RM_CreatePlaylist(name as String, firstTrack = invalid as Dynamic) as String
    list = RM_Playlists()
    id = "p" + RM_Now().ToStr()
    tracks = []
    if firstTrack <> invalid then tracks.Push(firstTrack)
    list.Unshift({ id: id, name: name, tracks: tracks })
    if not RM_SavePlaylists(list) then return ""
    return id
end function

' "added", "exists" o "full" (sin espacio en el registro).
function RM_AddToPlaylist(id as String, track as Object) as String
    list = RM_Playlists()
    for each p in list
        if p.id = id then
            for each t in p.tracks
                if t.id = track.id then return "exists"
            end for
            p.tracks.Push(track)
        end if
    end for
    if RM_SavePlaylists(list) then return "added"
    return "full"
end function

function RM_RemoveFromPlaylist(id as String, index as Integer) as Void
    list = RM_Playlists()
    for each p in list
        if p.id = id and index >= 0 and index < p.tracks.Count() then
            kept = []
            for i = 0 to p.tracks.Count() - 1
                if i <> index then kept.Push(p.tracks[i])
            end for
            p.tracks = kept
        end if
    end for
    RM_SavePlaylists(list)
end function

function RM_DeletePlaylist(id as String) as Void
    kept = []
    for each p in RM_Playlists()
        if p.id <> id then kept.Push(p)
    end for
    RM_SavePlaylists(kept)
end function

' Elemento "playlist propia" para listas y detalle.
function RM_PlaylistItem(p as Object) as Object
    cover = ""
    if p.tracks.Count() > 0 then cover = p.tracks[0].cover
    count = p.tracks.Count().ToStr() + " canciones"
    if p.tracks.Count() = 1 then count = "1 canción"
    return { type: "userplaylist", id: p.id, name: p.name, artists: count, cover: cover }
end function
