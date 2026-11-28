sub init()
    for each id in ["backLayers", "backdrop", "tint", "dark", "glow", "veil", "veilFade", "info", "coverGroup", "textGroup", "watchHint", "cover", "position", "title", "artist", "album", "idleTimer", "barTrack", "lyrics", "lyScroll", "lyNote", "lyAnim", "lyMove", "lyOn", "lyOff", "lyGrow", "lyShrink", "statusGroup", "spinner", "spin", "status", "barTrack", "barFill", "barLoad", "knob", "elapsed", "remaining", "controls"]
        m[id] = m.top.FindNode(id)
    end for
    m.spinner.scaleRotateCenter = [32, 32]
    m.controls.buttons = [
        { id: "shuffle", icon: "shuffle" }
        { id: "prev", icon: "prev" }
        { id: "rew", icon: "rew" }
        { id: "toggle", icon: "pause", big: true }
        { id: "ffwd", icon: "ffwd" }
        { id: "next", icon: "next" }
        { id: "repeat", icon: "repeat" }
        { id: "fav", icon: "heart" }
        { id: "lyrics", icon: "lyrics", active: true }
        { id: "queue", icon: "queue" }
        { id: "mode", icon: "video" }
    ]
    m.controls.focusedIndex = 3
    m.controls.ObserveField("selected", "onControl")
    m.trackId = ""
    m.lines = []
    m.plain = ""
    m.showLyrics = true
    m.lastLine = -2
    m.lastIcons = {}
    m.idleTimer.ObserveField("fire", "onIdle")
    m.lyricsFor = ""
    m.lineLabels = []
    m.lineY = []
    m.color = ""
    m.infoHidden = false
    applySettings()
end sub

sub onFocusIn()
    m.controls.SetFocus(true)
end sub

' Desenfoque y color dinámico según Ajustes.
sub applySettings()
    s = RM_Settings()
    m.blur = s.blur
    m.dyncolor = s.dyncolor
    m.backdrop.visible = m.blur
    m.color = "?"
    if m.top.state <> invalid then applyColor(RM_Str(m.top.state, ["color"]))
end sub

' Fondo y acentos con el color de la portada (Color dinámico).
sub applyColor(hex as String)
    if not m.dyncolor then hex = ""
    if hex = m.color then return
    m.color = hex
    if hex = "" then
        m.tint.opacity = 0
        m.position.color = "0x19D9FFFF"
        return
    end if
    m.tint.color = RM_Mix(hex, 0, 0.0)
    m.tint.opacity = 0.55
    ' Acento: el mismo tono aclarado para que se lea sobre el fondo oscuro.
    m.position.color = RM_Mix(hex, 255, 0.5)
end sub

' Modo Vídeo: el clip (detrás) sustituye a la portada y al fondo, con fundido de 2,5 s.
sub onVideoShown()
    shown = m.top.videoShown
    m.backLayers.visible = not shown
    m.coverGroup.visible = not shown
    m.veil.visible = shown
    if shown then
        ' Título y artista pegados a la esquina (zona segura de la tele): el clip queda despejado.
        m.textGroup.translation = [-730, -95]
        m.veilFade.control = "stop"
        if m.global.HasField("smooth") and m.global.smooth then
            m.veil.opacity = 1
            m.veilFade.control = "start"
        else
            m.veil.opacity = 0.42
        end if
        showControls(true)
    else
        m.textGroup.translation = [0, 0]
        showInfo()
    end if
    if m.top.state <> invalid then
        m.lastLine = -2
        updateLyrics(m.top.state.position)
    end if
end sub

sub showInfo()
    m.infoHidden = false
    m.info.visible = true
    m.watchHint.visible = false
    if m.top.videoShown then m.veil.opacity = 0.42
    showControls(true)
end sub

' Controles y barra de progreso: visibles al tocar el control; en modo Vídeo se ocultan a los 6 s
' para que el clip se vea a pantalla completa (título y letra siguen encima).
sub showControls(visible as Boolean)
    for each id in ["controls", "barTrack", "barFill", "knob", "elapsed", "remaining", "hint"]
        node = m.top.FindNode(id)
        if node <> invalid then
            if visible then
                node.opacity = 1
            else
                node.opacity = 0
            end if
        end if
    end for
    m.idleTimer.control = "stop"
    if visible and m.top.videoShown then m.idleTimer.control = "start"
    ' Con los controles ocultos los botones no atienden teclas: OK llega al reproductor y solo
    ' vuelve a mostrarlos (en vez de pulsar el botón que estaba enfocado).
    m.controls.passive = not visible
end sub

sub onIdle()
    if m.top.videoShown and not m.infoHidden then
        showControls(false)
        m.veil.opacity = 0.3
    end if
end sub

sub setButton(id as String, changes as Object)
    key = id + FormatJson(changes)
    prev = m.lastIcons.Lookup(id)
    if RM_IsStr(prev) and prev = key then return
    m.lastIcons[id] = key
    m.controls.callFunc("updateButton", { id: id, changes: changes })
end sub

sub onState()
    s = m.top.state
    if s = invalid then return
    track = s.track
    if RM_IsAA(track) then
        if track.id <> m.trackId or track.name <> m.title.text then newTrack(track)
        line = "REPRODUCIENDO · " + (s.index + 1).ToStr() + " DE " + s.count.ToStr()
        clip = RM_Str(s, ["clip"])
        if clip = "on" then
            line = line + " · VIDEOCLIP OFICIAL"
        else if clip = "searching" or clip = "starting" or clip = "waiting" then
            line = line + " · BUSCANDO VIDEOCLIP…"
        end if
        m.position.text = line
        setButton("mode", { active: clip = "on" or clip = "starting" or clip = "searching" or clip = "waiting" })
        ' Con videoclip en camino no se muestra la portada: se pasa directo al video.
        m.coverGroup.visible = not m.top.videoShown and clip <> "starting" and clip <> "waiting"
    end if
    applyColor(RM_Str(s, ["color"]))
    if RM_IsAA(track) and track.name <> "" and m.lyricsFor <> track.id then
        if RM_Str(s, ["videoId"]) <> "" then
            requestLyrics(track, s.videoId)
        else if RM_Str(track, ["source"]) = "file" then
            requestLyrics(track, "")
        end if
    end if
    ' Estado del audio
    busy = s.status = "loading" or s.status = "buffering"
    if busy or s.status = "error" then
        m.statusGroup.visible = true
        m.spinner.visible = busy
        if busy then
            m.spin.control = "start"
        else
            m.spin.control = "stop"
        end if
        m.status.text = s.message
    else
        m.statusGroup.visible = false
        m.spin.control = "stop"
    end if
    breath = m.top.FindNode("breath")
    smooth = m.global.HasField("smooth") and m.global.smooth
    if s.status = "playing" and smooth then
        if breath.state <> "running" then breath.control = "start"
    else if breath.state = "running" then
        breath.control = "pause"
    end if
    if s.status = "playing" or busy then
        setButton("toggle", { icon: "pause" })
    else
        setButton("toggle", { icon: "play" })
    end if
    setButton("shuffle", { active: s.shuffle })
    if s.repeat = "one" then
        setButton("repeat", { icon: "repeat_one", active: true })
    else
        setButton("repeat", { icon: "repeat", active: s.repeat = "all" })
    end if
    ' Progreso
    duration = s.duration
    if duration <= 0 and RM_IsAA(track) then duration = RM_Num(track, ["duration"]) / 1000.0
    playPos = s.position
    if playPos < 0 then playPos = 0
    pct = 0.0
    if duration > 0 then pct = playPos / duration
    if pct > 1 then pct = 1
    ' Un Poster con ancho 0 se dibuja a su tamaño natural: se oculta en su lugar.
    fillW = Int(1620 * pct)
    m.barFill.visible = fillW > 0
    if fillW > 0 then m.barFill.width = fillW
    m.knob.translation = [138 + fillW, 770]
    loadW = Int(1620 * s.progress)
    m.barLoad.visible = s.status = "loading" and loadW > 0 and loadW < 1620
    if loadW > 0 then m.barLoad.width = loadW
    m.elapsed.text = RM_Clock(playPos * 1000)
    if duration > 0 then
        m.remaining.text = "-" + RM_Clock((duration - playPos) * 1000)
    else
        m.remaining.text = ""
    end if
    updateLyrics(playPos)
end sub

sub newTrack(track as Object)
    sameSong = track.id = m.trackId
    m.trackId = track.id
    m.title.text = track.name
    m.artist.text = track.artists
    m.album.text = RM_Str(track, ["album"])
    cover = RM_Str(track, ["cover"])
    m.backdrop.uri = cover
    m.cover.uri = cover.Replace("ab67616d00001e02", "ab67616d0000b273")
    ' Baja el artista si el título ocupa dos líneas.
    rect = m.title.BoundingRect()
    extra = 0
    if rect.height > 80 then extra = 66
    m.artist.translation = [790, 270 + extra]
    m.album.translation = [790, 322 + extra]
    m.lyrics.translation = [790, 390 + extra]
    m.statusGroup.translation = [790, 400 + extra]
    if sameSong and m.lines.Count() > 0 then return
    if track.name = "" then
        ' Cola enviada desde el celular: los datos llegan enseguida.
        m.title.text = "Cargando…"
        return
    end if
    m.lines = []
    m.plain = ""
    m.lastLine = -2
    m.lyricsFor = ""
    buildLyrics([], "Buscando la letra…")
    m.top.favorite = RM_IsFavorite(track)
    onFavorite()
end sub

' La letra se pide cuando ya se sabe qué grabación suena: YouTube Music la da sincronizada con ella.
sub requestLyrics(track as Object, videoId as String)
    m.lyricsFor = track.id
    m.lyTask = CreateObject("roSGNode", "EngineTask")
    m.lyTask.ObserveField("result", "onLyrics")
    m.lyTask.request = { op: "lyrics", track: track, videoId: videoId }
    m.lyTask.control = "run"
end sub

sub onFavorite()
    if m.top.favorite then
        setButton("fav", { icon: "heart_fill", active: true })
    else
        setButton("fav", { icon: "heart", active: false })
    end if
end sub

sub onLyrics(event as Object)
    ' El resultado llega con el evento: m.lyTask pudo reemplazarse por una tarea más nueva.
    res = event.GetData()
    if not RM_IsAA(res) then return
    if res.id <> m.trackId then return
    if res.ok and RM_IsAA(res.data) then
        m.lines = res.data.lines
        m.plain = RM_Str(res.data, ["plain"])
    end if
    print "RMusic letra: "; m.lines.Count(); " líneas ("; RM_Str(res, ["data", "source"]); ") "; RM_Str(res, ["error"])
    if m.lines.Count() > 0 then
        texts = []
        for each line in m.lines
            texts.Push(line.text)
        end for
        buildLyrics(texts, "")
    else if m.plain <> "" then
        ' Letra sin tiempos: se muestra entera, sin resaltar.
        buildLyrics(m.plain.Split(Chr(10)), "")
        for each label in m.lineLabels
            label.opacity = 0.75
        end for
    else
        buildLyrics([], "Letra no disponible para esta canción")
    end if
    m.lastLine = -2
    if m.top.state <> invalid then updateLyrics(m.top.state.position)
end sub

' Una etiqueta por línea, una debajo de otra (las largas ocupan dos renglones).
sub buildLyrics(texts as Object, note as String)
    m.lyAnim.control = "stop"
    m.lyScroll.RemoveChildrenIndex(m.lyScroll.GetChildCount(), 0)
    m.lyScroll.translation = [0, 0]
    m.lineLabels = []
    m.lineY = []
    y = 0
    font = RM_Font(40, true)
    for i = 0 to texts.Count() - 1
        label = m.lyScroll.CreateChild("Label")
        label.id = "ln" + i.ToStr()
        label.width = 960
        label.wrap = true
        label.maxLines = 2
        label.font = font
        label.color = "0xFFFFFFFF"
        label.opacity = 0.3
        label.text = texts[i].Trim()
        label.translation = [0, y]
        h = label.BoundingRect().height
        if h < 40 then h = 40
        label.scaleRotateCenter = [0, h / 2]
        m.lineLabels.Push(label)
        m.lineY.Push(y)
        y = y + h + 22
    end for
    m.lyNote.text = note
    m.lyNote.visible = note <> ""
end sub

sub updateLyrics(playPos as Dynamic)
    withLyrics = m.showLyrics and not m.top.videoShown
    m.lyrics.visible = withLyrics and not m.statusGroup.visible
    m.album.visible = not (withLyrics and (m.lines.Count() > 0 or m.plain <> ""))
    if m.lines.Count() = 0 or m.lineLabels.Count() <> m.lines.Count() then return
    ms = playPos * 1000 + 250
    current = -1
    for i = 0 to m.lines.Count() - 1
        if m.lines[i].t <= ms then current = i
    end for
    if current = m.lastLine then return
    previous = m.lastLine
    m.lastLine = current
    ' La línea actual queda en el segundo renglón de la vista; antes de empezar, la primera arriba.
    target = [0, 0]
    if current >= 0 then target = [0, 90 - m.lineY[current]]
    if target[1] > 0 then target = [0, 0]
    smooth = m.global.HasField("smooth") and m.global.smooth and previous >= -1 and Abs(current - previous) <= 2
    if smooth then
        m.lyAnim.control = "stop"
        m.lyMove.keyValue = [m.lyScroll.translation, target]
        ' Las animaciones apuntan a la línea nueva y a la anterior (o a nada).
        onField = "lyNote.opacity"
        growField = "lyNote.scale"
        if current >= 0 then
            onField = "ln" + current.ToStr() + ".opacity"
            growField = "ln" + current.ToStr() + ".scale"
        end if
        offField = "lyNote.opacity"
        shrinkField = "lyNote.scale"
        if previous >= 0 then
            offField = "ln" + previous.ToStr() + ".opacity"
            shrinkField = "ln" + previous.ToStr() + ".scale"
        end if
        m.lyOn.fieldToInterp = onField
        m.lyGrow.fieldToInterp = growField
        m.lyOff.fieldToInterp = offField
        m.lyShrink.fieldToInterp = shrinkField
        if current < 0 then
            m.lyOn.keyValue = [0, 0]
        else
            m.lyOn.keyValue = [0.3, 1]
        end if
        if previous < 0 then
            m.lyOff.keyValue = [0, 0]
        else
            m.lyOff.keyValue = [1, 0.3]
        end if
        m.lyAnim.control = "start"
    else
        ' Salto (adelantar, retroceder) o sin Alta fluidez: sin animación.
        m.lyAnim.control = "stop"
        m.lyScroll.translation = target
        for i = 0 to m.lineLabels.Count() - 1
            m.lineLabels[i].opacity = 0.3
            m.lineLabels[i].scale = [1, 1]
        end for
        if current >= 0 then
            m.lineLabels[current].opacity = 1
            m.lineLabels[current].scale = [1.05, 1.05]
        end if
    end if
end sub

sub onControl()
    id = m.controls.selected
    if id = "lyrics" then
        m.showLyrics = not m.showLyrics
        setButton("lyrics", { active: m.showLyrics })
        m.lastLine = -2
        if m.top.state <> invalid then updateLyrics(m.top.state.position)
    else if id = "fav" then
        if m.top.state <> invalid and RM_Str(m.top.state, ["track", "source"]) = "file" then
            m.top.action = { type: "toast", text: "Las canciones del teléfono no se guardan en la tele" }
        else if m.top.state <> invalid and RM_IsAA(m.top.state.track) then
            m.top.favorite = RM_ToggleFavorite(m.top.state.track)
            if m.top.favorite then
                m.top.action = { type: "toast", text: "Guardada en Favoritos" }
            else
                m.top.action = { type: "toast", text: "Quitada de Favoritos" }
            end if
        end if
    else if id = "queue" then
        m.top.action = { type: "showQueue" }
    else
        m.top.action = { type: "player", cmd: id }
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if m.top.videoShown and m.controls.opacity < 1 and not m.infoHidden then
        ' La primera tecla solo vuelve a mostrar los controles (salvo reproducir/pausa y saltos).
        showControls(true)
        m.veil.opacity = 0.42
        if key <> "play" and key <> "fastforward" and key <> "rewind" and key <> "back" then return true
    end if
    if m.top.videoShown then
        m.idleTimer.control = "stop"
        m.idleTimer.control = "start"
    end if
    if m.infoHidden then
        ' Viendo el clip sin información: cualquier botón la vuelve a mostrar.
        showInfo()
        if key <> "play" and key <> "fastforward" and key <> "rewind" then return true
    end if
    if key = "down" and m.top.videoShown then
        m.top.action = { type: "player", cmd: "zoom" }
        return true
    end if
    if key = "up" and m.top.videoShown then
        m.infoHidden = true
        m.info.visible = false
        m.watchHint.visible = true
        m.veil.opacity = 0
        m.idleTimer.control = "stop"
        m.controls.passive = true
        return true
    end if
    if key = "back" then
        m.top.action = { type: "closePlayer" }
        return true
    else if key = "play" then
        m.top.action = { type: "player", cmd: "toggle" }
        return true
    else if key = "fastforward" then
        m.top.action = { type: "player", cmd: "ffwd" }
        return true
    else if key = "rewind" or key = "replay" then
        m.top.action = { type: "player", cmd: "rew" }
        return true
    else if key = "options" then
        if m.top.state <> invalid and RM_IsAA(m.top.state.track) then m.top.action = { type: "options", item: m.top.state.track, from: "player" }
        return true
    else if key = "up" or key = "down" or key = "left" or key = "right" then
        ' Las flechas no salen del reproductor.
        return true
    end if
    return false
end function
