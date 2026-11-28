' RMusic para Roku: navegación (menú lateral, pila de pantallas, reproductor, opciones, avisos).
' La cola y el audio están en PlayerLogic.brs.

sub init()
    m.top.backgroundColor = "0x07060CFF"
    print "RMusic registro libre: "; CreateObject("roRegistry").GetSpaceAvailable(); " bytes"
    m.global.AddFields({ navCollapsed: false })
    m.navCollapsed = false
    m.ambKey = ""
    m.ambQuick = ""
    m.miniFocused = false
    m.barFocused = false
    m.top.backgroundURI = ""
    for each id in ["screens", "nav", "ambient", "ambBack", "ambTint", "ambFade", "ambFadeValue", "navList", "mini", "miniCover", "miniIcon", "miniTitle", "miniArtist", "miniFill", "miniRing", "nowBar", "nowBarLayer", "barRing", "barCover", "barTitle", "barArtist", "barEqAnim", "barFill", "barX", "navBg", "navAnim", "navBgW", "navLineX", "navTitleO", "screensX", "playerLayer", "toast", "toastBg", "toastText", "menu", "splash", "audio", "toastTimer", "errorTimer", "startTimer", "clipTimer", "waitTimer", "saveTimer", "stateTimer", "syncTimer"]
        m[id] = m.top.FindNode(id)
    end for
    m.toastTimer.ObserveField("fire", "hideToast")
    m.menu.ObserveField("chosen", "onMenuChosen")
    m.menu.ObserveField("closed", "closeMenu")
    m.navList.ObserveField("itemSelected", "onNavSelected")
    m.splash.ObserveField("done", "onSplashDone")

    m.navItems = [
        { id: "home", title: "Inicio", icon: "home" }
        { id: "search", title: "Buscar", icon: "search" }
        { id: "library", title: "Biblioteca", icon: "library" }
        { id: "queue", title: "Cola", icon: "queue" }
        { id: "settings", title: "Ajustes", icon: "gear" }
    ]
    buildNav("home")

    m.roots = {}
    m.rootId = ""
    m.root = invalid
    m.stack = []
    m.playerOpen = false
    m.menuFromNav = false

    m.player = CreateObject("roSGNode", "PlayerScreen")
    m.player.visible = false
    m.player.ObserveField("action", "onAction")
    m.playerLayer.AppendChild(m.player)

    ' Ajustes visuales al alcance de todos los componentes (Alta fluidez).
    settings = RM_Settings()
    m.global.AddFields({ smooth: settings.smooth })
    PL_Init()
    RC_Init()

    ' Inicio empieza a cargar debajo de la animación de entrada.
    showRoot("home", false)
    m.splash.SetFocus(true)
    m.warm = CreateObject("roSGNode", "EngineTask")
    m.warm.ObserveField("result", "onWarm")
    m.warm.request = { op: "warmup" }
    m.warm.control = "run"
end sub

sub onWarm()
    res = m.warm.result
    if RM_IsAA(res) and not res.ok then print "RMusic: el motor no se pudo preparar: "; res.error
    m.splash.ready = true
end sub

sub onSplashDone()
    m.top.RemoveChild(m.splash)
    m.splash = invalid
    focusContent()
    RC_AfterSplash()
end sub

' ---------------------------------------------------------------- menú lateral

sub buildNav(current as String)
    content = CreateObject("roSGNode", "ContentNode")
    for each it in m.navItems
        n = content.CreateChild("ContentNode")
        n.AddFields({ navId: it.id, current: it.id = current })
        n.title = it.title
        n.HDPosterUrl = "pkg:/images/ic_" + it.icon + ".png"
    end for
    focused = m.navList.itemFocused
    m.navList.content = content
    if focused > 0 then m.navList.jumpToItem = focused
end sub

sub markNav(current as String)
    content = m.navList.content
    if content = invalid then return
    for i = 0 to content.GetChildCount() - 1
        n = content.GetChild(i)
        n.current = n.navId = current
    end for
end sub

sub onNavSelected()
    i = m.navList.itemSelected
    id = m.navItems[i].id
    if id = "player" then
        openPlayer()
    else
        showRoot(id, true)
    end if
end sub

sub focusNav()
    if m.playerOpen then return
    setNavCollapsed(false)
    setMiniFocus(false)
    setBarFocus(false)
    for i = 0 to m.navItems.Count() - 1
        if m.navItems[i].id = m.rootId then m.navList.jumpToItem = i
    end for
    m.navList.SetFocus(true)
end sub

' ---------------------------------------------------------------- pantallas

function topScreen() as Dynamic
    if m.stack.Count() > 0 then return m.stack[m.stack.Count() - 1]
    return m.root
end function

sub focusContent()
    if m.playerOpen then
        m.player.focusIn = true
        return
    end if
    setNavCollapsed(true)
    setMiniFocus(false)
    setBarFocus(false)
    s = topScreen()
    if s <> invalid then
        s.focusIn = true
        if not s.IsInFocusChain() then s.SetFocus(true)
    end if
end sub

' Menú lateral plegado (tira de iconos) mientras se navega el contenido; abierto con el foco.
sub setNavCollapsed(collapsed as Boolean)
    if m.navCollapsed = collapsed then return
    m.navCollapsed = collapsed
    m.global.navCollapsed = collapsed
    smooth = m.global.HasField("smooth") and m.global.smooth
    if collapsed then
        m.navBgW.keyValue = [300, 112]
        m.navLineX.keyValue = [[300, 0], [112, 0]]
        m.navTitleO.keyValue = [1, 0]
        m.screensX.keyValue = [[0, 0], [-200, 0]]
        m.barX.keyValue = [[0, 0], [-200, 0]]
    else
        m.navBgW.keyValue = [112, 300]
        m.navLineX.keyValue = [[112, 0], [300, 0]]
        m.navTitleO.keyValue = [0, 1]
        m.screensX.keyValue = [[-200, 0], [0, 0]]
        m.barX.keyValue = [[-200, 0], [0, 0]]
    end if
    if smooth then
        m.navAnim.control = "stop"
        m.navAnim.control = "start"
    else
        m.navBg.width = m.navBgW.keyValue[1]
        m.top.FindNode("navLine").translation = m.navLineX.keyValue[1]
        m.top.FindNode("navTitle").opacity = m.navTitleO.keyValue[1]
        m.screens.translation = m.screensX.keyValue[1]
        m.nowBarLayer.translation = m.barX.keyValue[1]
    end if
end sub

' ---------------------------------------------------------------- mini reproductor

' Visible en Inicio mientras hay algo en la cola (en las demás pantallas su sitio lo ocupa el
' contenido; ahí el botón * o "Sonando" abren el reproductor).
sub updateMini()
    onHome = m.rootId = "home" and m.stack.Count() = 0
    show = PL_HasQueue() and not m.playerOpen and onHome
    if m.mini.visible <> show then m.mini.visible = show
    showBar = PL_HasQueue() and not m.playerOpen and not onHome
    if m.nowBar.visible <> showBar then m.nowBar.visible = showBar
    if (not show and m.miniFocused = true) or (not showBar and m.barFocused = true) then focusContent()
end sub

sub setBarFocus(focused as Boolean)
    m.barFocused = focused
    m.barRing.visible = focused
    if focused then m.nowBar.SetFocus(true)
end sub

sub setMiniFocus(focused as Boolean)
    m.miniFocused = focused
    m.miniRing.visible = focused
    if focused then m.mini.SetFocus(true)
end sub

function makeRoot(id as String) as Object
    if m.roots.DoesExist(id) then return m.roots[id]
    s = invalid
    if id = "home" then
        s = CreateObject("roSGNode", "HomeScreen")
    else if id = "search" then
        s = CreateObject("roSGNode", "SearchScreen")
    else if id = "library" then
        s = CreateObject("roSGNode", "ListScreen")
        s.mode = "library"
    else if id = "queue" then
        s = CreateObject("roSGNode", "ListScreen")
        s.mode = "queue"
        s.queueState = PL_QueueState()
    else if id = "settings" then
        s = CreateObject("roSGNode", "SettingsScreen")
    end if
    s.ObserveField("action", "onAction")
    s.visible = false
    m.screens.AppendChild(s)
    m.roots[id] = s
    return s
end function

sub clearStack()
    for each s in m.stack
        m.screens.RemoveChild(s)
    end for
    m.stack = []
end sub

sub showRoot(id as String, focus as Boolean)
    clearStack()
    if m.root <> invalid then m.root.visible = false
    m.root = makeRoot(id)
    m.rootId = id
    m.root.visible = true
    animateIn(m.root)
    if id = "library" then m.root.refresh = true
    if id = "queue" then m.root.queueState = PL_QueueState()
    markNav(id)
    updateMini()
    if focus then focusContent()
end sub

sub pushScreen(s as Object)
    current = topScreen()
    if current <> invalid then current.visible = false
    s.ObserveField("action", "onAction")
    m.screens.AppendChild(s)
    m.stack.Push(s)
    s.visible = true
    animateIn(s)
    updateMini()
    focusContent()
end sub

' Transición suave al mostrar una pantalla: aparece y se desliza un poco desde la derecha.
sub animateIn(s as Object)
    if not (m.global.HasField("smooth") and m.global.smooth) then return
    m.screenCount = RM_Num(m, ["screenCount"]) + 1
    if s.id = "" then s.id = "scr" + Int(m.screenCount).ToStr()
    if m.scrAnim = invalid then
        m.scrAnim = m.top.CreateChild("Animation")
        m.scrAnim.duration = 0.35
        m.scrAnim.easeFunction = "outCubic"
        m.scrFade = m.scrAnim.CreateChild("FloatFieldInterpolator")
        m.scrFade.key = [0, 1]
        m.scrFade.keyValue = [0, 1]
        m.scrSlide = m.scrAnim.CreateChild("Vector2DFieldInterpolator")
        m.scrSlide.key = [0, 1]
        m.scrSlide.keyValue = [[70, 0], [0, 0]]
    end if
    m.scrAnim.control = "stop"
    m.scrFade.fieldToInterp = s.id + ".opacity"
    m.scrSlide.fieldToInterp = s.id + ".translation"
    s.opacity = 0
    m.scrAnim.control = "start"
end sub

sub popScreen()
    if m.stack.Count() = 0 then return
    s = m.stack.Pop()
    m.screens.RemoveChild(s)
    current = topScreen()
    current.visible = true
    animateIn(current)
    ' Un favorito pudo cambiar en la pantalla de arriba.
    if current.HasField("refresh") then current.refresh = true
    updateMini()
    focusContent()
end sub

sub openItem(item as Object)
    if not RM_IsAA(item) then return
    if item.type = "track" then
        PL_PlayList([item], 0, false)
        return
    end if
    if m.playerOpen then closePlayer()
    d = CreateObject("roSGNode", "DetailScreen")
    d.item = item
    pushScreen(d)
end sub

sub openPlayer()
    if not PL_HasQueue() then
        toast("No hay nada sonando. Elige una canción.")
        return
    end if
    m.playerOpen = true
    m.player.visible = true
    m.screens.visible = false
    m.nav.visible = false
    PL_Publish()
    m.player.focusIn = true
    setMiniFocus(false)
    setBarFocus(false)
    updateMini()
    PL_UpdateVideoVisibility()
end sub

sub closePlayer()
    if not m.playerOpen then return
    m.playerOpen = false
    m.player.visible = false
    m.screens.visible = true
    m.nav.visible = true
    s = topScreen()
    if s <> invalid and s.HasField("refresh") then s.refresh = true
    updateMini()
    focusContent()
    PL_UpdateVideoVisibility()
end sub

' ---------------------------------------------------------------- acciones de las pantallas

sub onAction(event as Object)
    a = event.GetData()
    if not RM_IsAA(a) then return
    t = a.type
    if t = "open" then
        openItem(a.item)
    else if t = "play" then
        PL_PlayList(a.tracks, a.index, RM_True(a.shuffle))
        openPlayer()
    else if t = "jump" then
        PL_PlayIndex(a.index)
        openPlayer()
    else if t = "player" then
        PL_Command(a)
    else if t = "closePlayer" then
        closePlayer()
    else if t = "showQueue" then
        closePlayer()
        showRoot("queue", true)
    else if t = "toast" then
        toast(a.text)
    else if t = "options" then
        openOptions(a)
    else if t = "newPlaylist" then
        askPlaylistName(invalid)
    else if t = "back" then
        popScreen()
    else if t = "resume" then
        PL_RestoreQueue(a.tracks, a.index, a.position)
        openPlayer()
    else if t = "settingsChanged" then
        PL_SettingsChanged(a.id)
    else if t = "confirm" then
        showMenu(a.title, [{ id: a.id, text: a.yes }, { id: "cancel", text: "Cancelar" }], { kind: "confirm", playlistId: RM_Str(a, ["playlistId"]) })
    end if
end sub

' ---------------------------------------------------------------- opciones (botón *)

sub openOptions(a as Object)
    item = a.item
    if not RM_IsAA(item) then return
    fav = RM_IsFavorite(item)
    favText = "Guardar en Favoritos"
    if fav then favText = "Quitar de Favoritos"
    options = []
    if item.type = "track" and RM_Str(item, ["source"]) = "file" then
        if a.from = "queue" then options.Push({ id: "remove", text: "Quitar de la cola" })
        if options.Count() = 0 then
            toast("Canción del teléfono: se controla desde el celular")
            return
        end if
    else if item.type = "track" then
        if a.from <> "player" then options.Push({ id: "play", text: "Reproducir ahora" })
        options.Push({ id: "next", text: "Reproducir a continuación" })
        options.Push({ id: "enqueue", text: "Añadir al final de la cola" })
        options.Push({ id: "fav", text: favText })
        options.Push({ id: "toplaylist", text: "Añadir a playlist…" })
        if a.from = "userplaylist" then options.Push({ id: "unplaylist", text: "Quitar de esta playlist" })
        if RM_Str(item, ["album_id"]) <> "" then options.Push({ id: "album", text: "Ir al álbum" })
        if RM_Str(item, ["artist_id"]) <> "" then options.Push({ id: "artist", text: "Ir al artista" })
        if a.from = "queue" then options.Push({ id: "remove", text: "Quitar de la cola" })
    else if item.type = "userplaylist" then
        options.Push({ id: "open", text: "Abrir" })
        options.Push({ id: "deleteplaylist", text: "Borrar playlist" })
    else
        options.Push({ id: "open", text: "Abrir" })
        options.Push({ id: "fav", text: favText })
    end if
    showMenu(item.name, options, { kind: "item", item: item, from: a.from, index: a.index, playlistId: RM_Str(a, ["playlistId"]) })
end sub

sub showMenu(title as String, options as Object, context as Object)
    m.menuFromNav = m.navList.IsInFocusChain()
    m.menu.context = context
    m.menu.title = title
    m.menu.options = options
    m.menu.visible = true
    m.menu.SetFocus(true)
end sub

sub closeMenu()
    m.menu.visible = false
    if m.menuFromNav = true and not m.playerOpen then
        focusNav()
    else
        focusContent()
    end if
end sub

sub onMenuChosen()
    chosen = m.menu.chosen
    ctx = chosen.context
    id = chosen.id
    closeMenu()
    if ctx.kind = "exit" then
        if id = "exit" then
            PL_Stop()
            m.top.exitApp = true
        end if
        return
    end if
    if ctx.kind = "confirm" then
        if id = "delete_playlist" then
            RM_DeletePlaylist(ctx.playlistId)
            toast("Playlist borrada")
            if m.stack.Count() > 0 then popScreen()
            if m.roots.DoesExist("library") then m.roots.library.refresh = true
        else if id = "clear_library" then
            RM_RegDelete("favs")
            RM_RegDelete("recent")
            toast("Favoritos y recientes borrados")
            if m.roots.DoesExist("library") then m.roots.library.refresh = true
            if m.roots.DoesExist("home") then m.roots.home.reload = true
        end if
        return
    end if
    if ctx.kind = "toplaylist" then
        if id = "new" then
            askPlaylistName(ctx.item)
        else
            result = RM_AddToPlaylist(id, ctx.item)
            if result = "added" then
                toast("Añadida a «" + RC_PlaylistName(id) + "»")
            else if result = "exists" then
                toast("Ya estaba en esa playlist")
            else
                toast("No hay más espacio en la tele para playlists")
            end if
            refreshScreens()
        end if
        return
    end if
    item = ctx.item
    if id = "toplaylist" then
        options = [{ id: "new", text: "+ Nueva playlist" }]
        for each p in RM_Playlists()
            options.Push({ id: p.id, text: p.name + "  (" + p.tracks.Count().ToStr() + ")" })
        end for
        showMenu("Añadir «" + item.name + "» a…", options, { kind: "toplaylist", item: item })
        return
    else if id = "deleteplaylist" then
        showMenu("¿Borrar la playlist «" + item.name + "»?", [{ id: "delete_playlist", text: "Borrar" }, { id: "cancel", text: "Cancelar" }], { kind: "confirm", playlistId: item.id })
        return
    else if id = "unplaylist" then
        RM_RemoveFromPlaylist(ctx.playlistId, ctx.index)
        toast("Quitada de la playlist")
        refreshScreens()
        return
    end if
    if id = "play" then
        PL_PlayList([item], 0, false)
        openPlayer()
    else if id = "next" then
        PL_PlayNext(item)
        toast("Sonará a continuación: " + item.name)
    else if id = "enqueue" then
        PL_Enqueue(item)
        toast("Añadida a la cola: " + item.name)
    else if id = "fav" then
        if RM_ToggleFavorite(item) then
            toast("Guardado en Favoritos")
        else
            toast("Quitado de Favoritos")
        end if
        PL_RefreshFavorite()
        s = topScreen()
        if s <> invalid and s.HasField("refresh") then s.refresh = true
    else if id = "album" then
        openItem({ type: "album", id: item.album_id, name: item.album, artists: item.artists, cover: item.cover })
    else if id = "artist" then
        openItem({ type: "artist", id: item.artist_id, name: item.artists.Split(",")[0], artists: "", cover: "" })
    else if id = "open" then
        openItem(item)
    else if id = "remove" then
        PL_Remove(ctx.index)
    end if
end sub

' ---------------------------------------------------------------- avisos

sub toast(text as String)
    m.toastText.text = text
    w = Int(m.toastText.BoundingRect().width) + 80
    if w > 1500 then
        w = 1500
        m.toastText.width = 1420
    else
        m.toastText.width = 0
    end if
    m.toastBg.width = w
    x = Int((1920 - w) / 2)
    m.toast.translation = [x, 930]
    m.toastText.translation = [40, 0]
    m.toast.visible = true
    m.toastTimer.control = "stop"
    m.toastTimer.control = "start"
end sub

sub hideToast()
    m.toast.visible = false
end sub

' ---------------------------------------------------------------- teclas que no atendió nadie

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if m.splash <> invalid then return true
    if key = "play" then
        PL_Command({ cmd: "toggle" })
        return true
    else if key = "fastforward" then
        PL_Command({ cmd: "ffwd" })
        return true
    else if key = "rewind" or key = "replay" then
        PL_Command({ cmd: "rew" })
        return true
    end if
    if m.playerOpen then return false
    navFocused = m.navList.IsInFocusChain()
    if m.miniFocused = true then
        ' Mini reproductor: OK abre la pantalla completa de la canción o el video.
        if key = "OK" then
            openPlayer()
        else if key = "down" or key = "back" then
            focusContent()
        else if key = "left" then
            focusNav()
        end if
        return true
    end if
    if m.barFocused = true then
        ' Barra "Reproduciendo": OK abre la pantalla completa de la canción o el video.
        if key = "OK" then
            openPlayer()
        else if key = "up" or key = "back" then
            focusContent()
        else if key = "left" then
            focusNav()
        end if
        return true
    end if
    if key = "down" and not navFocused and m.nowBar.visible then
        setNavCollapsed(true)
        setBarFocus(true)
        return true
    end if
    if key = "up" and not navFocused and m.mini.visible then
        setNavCollapsed(true)
        setMiniFocus(true)
        return true
    end if
    if key = "options" then
        openPlayer()
        return true
    else if key = "left" and not navFocused then
        focusNav()
        return true
    else if key = "right" and navFocused then
        focusContent()
        return true
    else if key = "back" then
        if m.stack.Count() > 0 then
            popScreen()
        else if navFocused then
            showMenu("¿Salir de RMusic?", [{ id: "exit", text: "Salir" }, { id: "stay", text: "Cancelar" }], { kind: "exit" })
        else
            focusNav()
        end if
        return true
    end if
    return false
end function

' ---------------------------------------------------------------- fondo dinámico

' Fondo de todas las pantallas con la portada (desenfocada) y el color de la canción que suena.
' Cambia con un fundido cuando cambia la canción o llega su color.
sub updateAmbient(track as Dynamic, color as String)
    ' Se llama en cada publicación del estado: sin cambios de canción ni color, no hace nada.
    quick = "-"
    if track <> invalid then quick = RM_Str(track, ["id"]) + RM_Str(track, ["cover"]) + color
    if quick = m.ambQuick then return
    m.ambQuick = quick
    settings = RM_Settings()
    if track = invalid or (not settings.blur and not settings.dyncolor) then
        if m.ambKey <> "" then
            m.ambKey = ""
            m.ambient.opacity = 0
        end if
        return
    end if
    cover = ""
    if settings.blur then cover = RM_Str(track, ["cover"])
    if not settings.dyncolor then color = ""
    key = cover + "|" + color
    if key = m.ambKey then return
    first = m.ambKey = ""
    m.ambKey = key
    m.ambBack.visible = cover <> ""
    if cover <> "" then m.ambBack.uri = cover
    if color <> "" then
        m.ambTint.color = RM_Mix(color, 0, 0.1)
        m.ambTint.opacity = 0.42
    else
        m.ambTint.opacity = 0
    end if
    smooth = m.global.HasField("smooth") and m.global.smooth
    if smooth then
        m.ambFade.control = "stop"
        if first then
            m.ambFadeValue.keyValue = [0, 0.5, 1]
        else
            m.ambFadeValue.keyValue = [1, 0.15, 1]
        end if
        m.ambFade.control = "start"
    else
        m.ambient.opacity = 1
    end if
end sub

' ---------------------------------------------------------------- playlists propias

function RC_PlaylistName(id as String) as String
    p = RM_PlaylistById(id)
    if p = invalid then return ""
    return p.name
end function

sub refreshScreens()
    s = topScreen()
    if s <> invalid and s.HasField("refresh") then s.refresh = true
    if m.roots.DoesExist("library") then m.roots.library.refresh = true
end sub

' Teclado en pantalla para el nombre de una playlist nueva (con una primera canción opcional).
sub askPlaylistName(track as Dynamic)
    m.pendingPlaylistTrack = track
    dlg = CreateObject("roSGNode", "StandardKeyboardDialog")
    if dlg = invalid then dlg = CreateObject("roSGNode", "KeyboardDialog")
    dlg.title = "Nueva playlist"
    if dlg.HasField("message") then dlg.message = ["Escribe el nombre (también con la voz del control)."]
    dlg.buttons = ["Crear", "Cancelar"]
    dlg.ObserveField("buttonSelected", "onPlaylistDialog")
    m.playlistDialog = dlg
    m.top.dialog = dlg
end sub

sub onPlaylistDialog()
    dlg = m.playlistDialog
    if dlg = invalid then return
    name = ""
    if dlg.HasField("text") then name = dlg.text.Trim()
    if name = "" and dlg.HasField("keyboard") and dlg.keyboard <> invalid then name = dlg.keyboard.text.Trim()
    pressed = dlg.buttonSelected
    dlg.close = true
    m.playlistDialog = invalid
    if pressed <> 0 then return
    if name = "" then name = "Mi playlist"
    id = RM_CreatePlaylist(name, m.pendingPlaylistTrack)
    if id = "" then
        toast("No hay más espacio en la tele para playlists")
    else if m.pendingPlaylistTrack <> invalid then
        toast("Playlist «" + name + "» creada con «" + m.pendingPlaylistTrack.name + "»")
    else
        toast("Playlist «" + name + "» creada")
    end if
    m.pendingPlaylistTrack = invalid
    refreshScreens()
end sub
