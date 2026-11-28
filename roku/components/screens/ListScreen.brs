sub init()
    m.heading = m.top.FindNode("heading")
    m.info = m.top.FindNode("info")
    m.buttons = m.top.FindNode("buttons")
    m.list = m.top.FindNode("list")
    m.empty = m.top.FindNode("empty")
    m.list.ObserveField("itemSelected", "onSelected")
    m.buttons.ObserveField("selected", "onButton")
    m.entries = []
end sub

sub reload()
    if m.top.mode = "favorites" or m.top.mode = "library" then
        loadFavorites()
    else if m.top.mode = "queue" then
        onQueue()
    end if
end sub

sub loadFavorites()
    m.heading.text = "Biblioteca"
    favs = RM_Favorites()
    playlists = RM_Playlists()
    groups = [
        { type: "track", title: "Canciones" }
        { type: "album", title: "Álbumes" }
        { type: "playlist", title: "Playlists" }
        { type: "artist", title: "Artistas" }
    ]
    content = CreateObject("roSGNode", "ContentNode")
    m.entries = []
    songs = 0
    ' Primero tus playlists, luego los favoritos (canciones, álbumes, playlists, artistas).
    for each p in playlists
        item = RM_PlaylistItem(p)
        node = RM_ItemNode(content, item, true)
        node.description = RM_Subtitle(item)
        m.entries.Push(item)
    end for
    for each g in groups
        for each f in favs
            if f.type = g.type then
                node = RM_ItemNode(content, f, true)
                if f.type <> "track" then node.description = RM_Subtitle(f)
                m.entries.Push(f)
                if f.type = "track" then songs = songs + 1
            end if
        end for
    end for
    m.info.text = playlists.Count().ToStr() + " playlists · " + favs.Count().ToStr() + " favoritos · * para opciones"
    showList(content, "Tu biblioteca está vacía." + Chr(10) + "Crea una playlist, o guarda canciones y álbumes con el corazón o el botón *.")
    buttons = [{ id: "newPlaylist", text: "Nueva playlist", icon: "plus" }]
    if songs > 0 then
        buttons.Push({ id: "play", text: "Favoritas", icon: "play" })
        buttons.Push({ id: "shuffle", icon: "shuffle" })
    end if
    m.buttons.buttons = buttons
    m.buttons.visible = true
    m.list.translation = [340, 290]
    m.list.numRows = 6
end sub

sub onQueue()
    if m.top.mode <> "queue" then return
    state = m.top.queueState
    m.heading.text = "Cola"
    content = CreateObject("roSGNode", "ContentNode")
    m.entries = []
    current = -1
    if state <> invalid and RM_IsArr(state.queue) then
        current = state.index
        for i = 0 to state.queue.Count() - 1
            t = state.queue[i]
            node = RM_ItemNode(content, t, true)
            node.playing = i = current
            m.entries.Push(t)
        end for
    end if
    if m.entries.Count() > 0 then
        m.info.text = m.entries.Count().ToStr() + " canciones · OK para saltar · * para opciones"
    else
        m.info.text = ""
    end if
    m.buttons.visible = false
    m.list.translation = [340, 200]
    m.list.numRows = 6
    hadFocus = m.list.IsInFocusChain()
    focused = m.list.itemFocused
    showList(content, "La cola está vacía." + Chr(10) + "Elige una canción en Inicio, Buscar o Favoritos.")
    if m.entries.Count() > 0 then
        if focused >= 0 and focused < m.entries.Count() and hadFocus then
            m.list.jumpToItem = focused
        else if current >= 0 then
            m.list.jumpToItem = current
        end if
    end if
end sub

sub showList(content as Object, emptyText as String)
    m.list.content = content
    m.empty.text = emptyText
    m.empty.visible = m.entries.Count() = 0
    if m.top.IsInFocusChain() and not m.list.IsInFocusChain() and not m.buttons.IsInFocusChain() then onFocusIn()
end sub

sub onFocusIn()
    if m.entries.Count() > 0 then
        m.list.SetFocus(true)
    else if m.buttons.visible then
        m.buttons.SetFocus(true)
    else
        m.top.SetFocus(true)
    end if
end sub

function favoriteTracks() as Object
    out = []
    for each e in m.entries
        if e.type = "track" then out.Push(e)
    end for
    return out
end function

sub onButton()
    if m.buttons.selected = "newPlaylist" then
        m.top.action = { type: "newPlaylist" }
        return
    end if
    tracks = favoriteTracks()
    if tracks.Count() > 0 then m.top.action = { type: "play", tracks: tracks, index: 0, shuffle: m.buttons.selected = "shuffle" }
end sub

sub onSelected()
    i = m.list.itemSelected
    if i < 0 or i >= m.entries.Count() then return
    entry = m.entries[i]
    if m.top.mode = "queue" then
        m.top.action = { type: "jump", index: i }
    else if entry.type = "track" then
        tracks = favoriteTracks()
        start = 0
        for j = 0 to tracks.Count() - 1
            if tracks[j].id = entry.id then start = j
        end for
        m.top.action = { type: "play", tracks: tracks, index: start }
    else
        m.top.action = { type: "open", item: entry }
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if m.list.IsInFocusChain() then
        if key = "up" and m.buttons.visible then
            m.buttons.SetFocus(true)
            return true
        else if key = "options" then
            i = m.list.itemFocused
            if i >= 0 and i < m.entries.Count() then
                m.top.action = { type: "options", item: m.entries[i], from: m.top.mode, index: i }
            end if
            return true
        end if
    else if m.buttons.IsInFocusChain() then
        if key = "down" and m.entries.Count() > 0 then
            m.list.SetFocus(true)
            return true
        end if
    end if
    return false
end function
