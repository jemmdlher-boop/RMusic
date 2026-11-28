sub init()
    m.cover = m.top.FindNode("cover")
    m.kind = m.top.FindNode("kind")
    m.title = m.top.FindNode("title")
    m.subtitle = m.top.FindNode("subtitle")
    m.buttons = m.top.FindNode("buttons")
    m.list = m.top.FindNode("list")
    m.status = m.top.FindNode("status")
    m.spinner = m.top.FindNode("spinner")
    m.spinner.scaleRotateCenter = [48, 48]
    m.spin = m.top.FindNode("spin")
    m.buttons.ObserveField("selected", "onButton")
    m.list.ObserveField("itemSelected", "onSelected")
    m.heroBack = m.top.FindNode("heroBack")
    m.heroTint = m.top.FindNode("heroTint")
    m.data = invalid
    m.entries = []
end sub

sub load()
    item = m.top.item
    m.kind.text = RM_Kind(item)
    m.title.text = RM_Str(item, ["name"])
    m.cover.uri = BigCover(RM_Str(item, ["cover"]))
    m.heroBack.uri = RM_Str(item, ["cover"])
    color = RM_Str(item, ["color"])
    if color <> "" then
        m.heroTint.color = RM_Mix(color, 0, 0.2)
        m.heroTint.opacity = 0.4
    end if
    setSubtitle(RM_Subtitle(item))
    if item.type = "userplaylist" then
        ' Playlist propia: está en la tele, no hace falta pedirla.
        setButtons()
        showUserPlaylist()
        return
    end if
    m.spinner.visible = true
    m.spin.control = "start"
    m.status.visible = false
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onResult")
    task.request = { op: "details", kind: item.type, id: item.id }
    task.control = "run"
    m.task = task
    setButtons()
end sub

function BigCover(url as String) as String
    return url.Replace("ab67616d00001e02", "ab67616d0000b273")
end function

' Coloca subtítulo y botones debajo del título, que puede ocupar de 1 a 3 líneas.
sub setSubtitle(text as String)
    m.subtitle.text = text
    titleRect = m.title.BoundingRect()
    y = 562 + Int(titleRect.height) + 12
    m.subtitle.translation = [340, y]
    subRect = m.subtitle.BoundingRect()
    m.buttons.translation = [340, y + Int(subRect.height) + 28]
end sub

sub setButtons()
    fav = RM_IsFavorite(m.top.item)
    heart = "heart"
    if fav then heart = "heart_fill"
    label = "Reproducir"
    if m.top.item.type = "artist" then label = "Populares"
    if m.top.item.type = "userplaylist" then
        m.buttons.buttons = [
            { id: "play", text: label, icon: "play" }
            { id: "shuffle", icon: "shuffle" }
            { id: "delete", icon: "trash" }
        ]
        return
    end if
    m.buttons.buttons = [
        { id: "play", text: label, icon: "play" }
        { id: "shuffle", icon: "shuffle" }
        { id: "fav", icon: heart, active: fav }
    ]
end sub

sub onRefresh()
    if m.top.item = invalid then return
    if m.top.item.type = "userplaylist" then
        showUserPlaylist()
    else
        setButtons()
    end if
end sub

' Canciones de una playlist propia (del registro de la tele).
sub showUserPlaylist()
    p = RM_PlaylistById(m.top.item.id)
    if p = invalid then
        m.top.action = { type: "back" }
        return
    end if
    m.title.text = p.name
    if p.tracks.Count() > 0 then
        m.cover.uri = BigCover(p.tracks[0].cover)
        m.heroBack.uri = p.tracks[0].cover
    end if
    total = 0
    for each t in p.tracks
        total = total + RM_Num(t, ["duration"])
    end for
    songs = p.tracks.Count().ToStr() + " canciones"
    if p.tracks.Count() = 1 then songs = "1 canción"
    setSubtitle("Tu playlist" + Chr(10) + songs + " · " + Int(total / 60000).ToStr() + " min")
    content = CreateObject("roSGNode", "ContentNode")
    m.entries = []
    for each t in p.tracks
        RM_ItemNode(content, t, true)
        m.entries.Push(t)
    end for
    focused = m.list.itemFocused
    m.list.content = content
    if focused > 0 and focused < m.entries.Count() then m.list.jumpToItem = focused
    m.status.text = "Esta playlist está vacía." + Chr(10) + "Añade canciones con el botón * del control → Añadir a playlist."
    m.status.visible = m.entries.Count() = 0
    if m.top.IsInFocusChain() and not m.buttons.IsInFocusChain() then onFocusIn()
end sub

sub onResult(event as Object)
    ' El resultado llega con el evento: m.task pudo reemplazarse por una tarea más nueva.
    res = event.GetData()
    if not RM_IsAA(res) then return
    m.spinner.visible = false
    m.spin.control = "stop"
    if not res.ok then
        m.status.text = "No se pudo abrir: " + res.error
        m.status.visible = true
        return
    end if
    m.data = res.data
    item = m.top.item
    if RM_Str(m.data, ["cover"]) <> "" then m.cover.uri = BigCover(m.data.cover)
    if RM_Str(m.data, ["name"]) <> "" then m.title.text = m.data.name
    content = CreateObject("roSGNode", "ContentNode")
    m.entries = []
    if item.type = "artist" then
        setSubtitle("Artista · " + m.data.top.Count().ToStr() + " populares · " + m.data.albums.Count().ToStr() + " lanzamientos")
        ' Lista plana (populares y luego discografía): el subtítulo dice qué es cada fila.
        for each t in m.data.top
            RM_ItemNode(content, t, true)
            m.entries.Push(t)
        end for
        for each a in m.data.albums
            RM_ItemNode(content, a)
            m.entries.Push(a)
        end for
    else
        count = m.data.tracks.Count()
        total = 0
        for each t in m.data.tracks
            total = total + RM_Num(t, ["duration"])
        end for
        info = RM_Subtitle(m.data)
        if item.type = "playlist" and RM_Str(m.data, ["owner"]) <> "" then info = "Playlist · " + m.data.owner
        songs = count.ToStr() + " canciones"
        if count = 1 then songs = "1 canción"
        setSubtitle(info + Chr(10) + songs + " · " + Int(total / 60000).ToStr() + " min")
        for each t in m.data.tracks
            RM_ItemNode(content, t, item.type = "playlist")
            m.entries.Push(t)
        end for
    end if
    m.list.content = content
    if m.entries.Count() = 0 then
        m.status.text = "No hay canciones disponibles."
        m.status.visible = true
    end if
    if m.top.IsInFocusChain() then onFocusIn()
end sub

function trackList() as Object
    out = []
    for each e in m.entries
        if e.type = "track" then out.Push(e)
    end for
    return out
end function

sub onButton()
    id = m.buttons.selected
    if id = "play" or id = "shuffle" then
        tracks = trackList()
        if tracks.Count() = 0 then
            m.top.action = { type: "toast", text: "Aún no hay canciones para reproducir." }
            return
        end if
        m.top.action = { type: "play", tracks: tracks, index: 0, shuffle: id = "shuffle" }
    else if id = "delete" then
        m.top.action = { type: "confirm", id: "delete_playlist", title: "¿Borrar la playlist «" + m.title.text + "»?", yes: "Borrar", playlistId: m.top.item.id }
    else if id = "fav" then
        saved = RM_ToggleFavorite(m.top.item)
        setButtons()
        m.buttons.focusedIndex = 2
        if saved then
            m.top.action = { type: "toast", text: "Guardado en Favoritos" }
        else
            m.top.action = { type: "toast", text: "Quitado de Favoritos" }
        end if
    end if
end sub

sub onSelected()
    i = m.list.itemSelected
    if i < 0 or i >= m.entries.Count() then return
    entry = m.entries[i]
    if entry.type = "track" then
        tracks = trackList()
        start = 0
        for j = 0 to tracks.Count() - 1
            if tracks[j].id = entry.id then start = j
        end for
        m.top.action = { type: "play", tracks: tracks, index: start }
    else
        m.top.action = { type: "open", item: entry }
    end if
end sub

sub onFocusIn()
    if m.entries.Count() > 0 then
        m.list.SetFocus(true)
    else
        m.buttons.SetFocus(true)
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if m.list.IsInFocusChain() then
        if key = "left" then
            m.buttons.SetFocus(true)
            return true
        else if key = "options" then
            i = m.list.itemFocused
            if i >= 0 and i < m.entries.Count() then
                if m.top.item.type = "userplaylist" then
                    m.top.action = { type: "options", item: m.entries[i], from: "userplaylist", index: i, playlistId: m.top.item.id }
                else
                    m.top.action = { type: "options", item: m.entries[i] }
                end if
            end if
            return true
        end if
    else if m.buttons.IsInFocusChain() then
        if key = "right" and m.entries.Count() > 0 then
            m.list.SetFocus(true)
            return true
        end if
    end if
    return false
end function
