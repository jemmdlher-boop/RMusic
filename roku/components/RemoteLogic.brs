' RMusic para Roku: control desde el celular, solo por la red de la casa (sin servidores).
'
' El celular encuentra el Roku por SSDP y usa ECP (puerto 8060):
'   - canal cerrado:  POST http://IP:8060/launch/dev?<parámetros>   → llegan en Main(args)
'   - canal abierto:  POST http://IP:8060/input?<parámetros>        → llegan como roInputEvent
' main.brs pasa los parámetros a la escena (campo remoteCommand).
'
' Parámetros: rmusic_cmd = load | toggle | pause | resume | next | previous | seek | stop
'   load: ids (IDs de Spotify separados por coma, máx. 50), index, position_ms
'   seek: position_ms
'   siempre: reply = URL base del celular (p. ej. http://192.168.1.20:8766/rmusic-connect)
' La tele avisa con POST {reply}/api/tv-state en cada cambio y cada 5 s mientras suena.

sub RC_Init()
    m.replyUrl = ""
    m.rcKey = ""
    m.rcPendingOpen = false
    m.notifier = CreateObject("roSGNode", "NotifyTask")
    m.notifier.control = "run"
    m.stateTimer.ObserveField("fire", "onStateTimer")
    m.deviceName = ""
    di = CreateObject("roDeviceInfo")
    if FindMemberFunction(di, "GetFriendlyName") <> invalid then m.deviceName = di.GetFriendlyName()
    if m.deviceName = "" then m.deviceName = di.GetModelDisplayName()
end sub

' Solo direcciones de la red local (para que nadie use la tele para llamar a otra parte).
function RC_ValidReply(url as String) as Boolean
    re = CreateObject("roRegex", "^http://(192\.168\.\d{1,3}\.\d{1,3}|10\.\d{1,3}\.\d{1,3}\.\d{1,3}|172\.(1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|169\.254\.\d{1,3}\.\d{1,3})(:\d{1,5})?(/[A-Za-z0-9._~/-]*)?(\?[A-Za-z0-9._~=&%+-]*)?$", "")
    return re.IsMatch(url)
end function

function RC_Param(cmd as Object, name as String) as String
    v = cmd.Lookup(name)
    if RM_IsStr(v) then return v.Trim()
    if RM_IsNum(v) then return RM_NumStr(v)
    return ""
end function

sub onRemoteCommand()
    cmd = m.top.remoteCommand
    if not RM_IsAA(cmd) then return
    name = LCase(RC_Param(cmd, "rmusic_cmd"))
    if name = "" then return
    reply = RC_Param(cmd, "reply")
    if reply <> "" then
        if Right(reply, 1) = "/" then reply = Left(reply, Len(reply) - 1)
        if RC_ValidReply(reply) then
            m.replyUrl = reply
        else
            print "RMusic control: dirección de respuesta rechazada: "; reply
        end if
    end if
    print "RMusic control: "; name
    if name = "load" then
        RC_Load(cmd)
    else if name = "toggle" then
        PL_Command({ cmd: "toggle" })
    else if name = "pause" then
        PL_Command({ cmd: "pause" })
    else if name = "resume" then
        PL_Command({ cmd: "resume" })
    else if name = "next" then
        PL_Command({ cmd: "next" })
    else if name = "previous" then
        PL_Command({ cmd: "prev" })
    else if name = "seek" then
        PL_SeekTo(RM_Val(RC_Param(cmd, "position_ms")) / 1000.0)
    else if name = "stop" then
        PL_Stop()
    end if
    ' Cada orden recibe una respuesta, aunque no cambie nada visible (p. ej. seek).
    before = m.rcKey
    RC_StateChanged()
    if m.rcKey = before then RC_Notify()
end sub

' Cola enviada por el celular: suena enseguida con los IDs y los datos llegan después.
sub RC_Load(cmd as Object)
    queueUrl = RC_Param(cmd, "queue_url")
    if queueUrl <> "" then
        if not RC_ValidReply(queueUrl) then
            print "RMusic control: queue_url rechazada: "; queueUrl
            return
        end if
        ' La cola (catálogo y canciones del teléfono) se pide al celular; luego RC_LoadItems.
        m.rcLoad = { index: Int(RM_Val(RC_Param(cmd, "index"))), startMs: RM_Val(RC_Param(cmd, "position_ms")) }
        task = CreateObject("roSGNode", "EngineTask")
        task.ObserveField("result", "onRemoteQueue")
        task.request = { op: "fetchQueue", url: queueUrl }
        task.control = "run"
        m.rcQueueTask = task
        return
    end if
    idRe = CreateObject("roRegex", "^[A-Za-z0-9]{22}$", "")
    ids = []
    for each id in RC_Param(cmd, "ids").Split(",")
        id = id.Trim()
        if idRe.IsMatch(id) and ids.Count() < 50 then ids.Push(id)
    end for
    if ids.Count() = 0 then return
    index = Int(RM_Val(RC_Param(cmd, "index")))
    if index < 0 or index >= ids.Count() then index = 0
    startMs = RM_Val(RC_Param(cmd, "position_ms"))
    tracks = []
    for each id in ids
        tracks.Push({ type: "track", id: id, name: "", artists: "", cover: "", duration: 0 })
    end for
    PL_PlayList(tracks, index, false)
    if startMs > 0 then m.pendingSeek = startMs / 1000.0
    ' La canción elegida primero, luego el resto en bloques en paralelo.
    RC_FetchTracks([ids[index]])
    rest = []
    for i = 0 to ids.Count() - 1
        if i <> index then rest.Push(ids[i])
        if rest.Count() = 10 or (i = ids.Count() - 1 and rest.Count() > 0) then
            RC_FetchTracks(rest)
            rest = []
        end if
    end for
    if m.splash <> invalid then
        m.rcPendingOpen = true
    else
        if m.menu.visible then closeMenu()
        openPlayer()
    end if
end sub

sub onRemoteQueue(event as Object)
    res = event.GetData()
    if not RM_IsAA(res) or not res.ok then
        print "RMusic control: no se pudo leer la cola del teléfono: "; RM_Str(res, ["error"])
        toast("No se pudo leer la cola del teléfono")
        return
    end if
    RC_LoadItems(res.data, m.rcLoad.index, m.rcLoad.startMs)
end sub

' items: [{kind: "spotify", id} | {kind: "file", id, url, format, name, artists, album, duration_ms, cover_url}]
sub RC_LoadItems(items as Object, index as Integer, startMs as Dynamic)
    idRe = CreateObject("roRegex", "^[A-Za-z0-9]{22}$", "")
    tracks = []
    spotifyIds = []
    for each it in items
        if tracks.Count() < 200 and RM_IsAA(it) then
            kind = RM_Str(it, ["kind"])
            id = RM_Str(it, ["id"])
            if kind = "spotify" and idRe.IsMatch(id) then
                tracks.Push({ type: "track", id: id, name: "", artists: "", cover: "", duration: 0 })
                spotifyIds.Push(id)
            else if kind = "file" and id <> "" and RC_ValidReply(RM_Str(it, ["url"])) then
                cover = RM_Str(it, ["cover_url"])
                if not RC_ValidReply(cover) then cover = ""
                name = RM_Str(it, ["name"])
                if name = "" then name = "Canción del teléfono"
                tracks.Push({
                    type: "track", id: id, source: "file", url: RM_Str(it, ["url"]), format: RM_Str(it, ["format"]),
                    name: name, artists: RM_Str(it, ["artists"]), album: RM_Str(it, ["album"]),
                    duration: RM_Num(it, ["duration_ms"]), cover: cover
                })
            end if
        end if
    end for
    if tracks.Count() = 0 then return
    if index < 0 or index >= tracks.Count() then index = 0
    PL_PlayList(tracks, index, false)
    if startMs > 0 and RM_Str(tracks[index], ["source"]) <> "file" then m.pendingSeek = startMs / 1000.0
    ' Si la canción elegida es del teléfono ya empezó: el salto se aplica al volver a cargarla.
    if RM_Str(tracks[index], ["source"]) = "file" and startMs > 0 then PL_SeekWhenReady(startMs / 1000.0)
    batch = []
    for i = 0 to spotifyIds.Count() - 1
        batch.Push(spotifyIds[i])
        if batch.Count() = 10 or i = spotifyIds.Count() - 1 then
            RC_FetchTracks(batch)
            batch = []
        end if
    end for
    RC_OpenPlayer()
end sub

sub RC_OpenPlayer()
    if m.splash <> invalid then
        m.rcPendingOpen = true
    else
        if m.menu.visible then closeMenu()
        openPlayer()
    end if
end sub

sub RC_AfterSplash()
    if m.rcPendingOpen then
        m.rcPendingOpen = false
        openPlayer()
    end if
end sub

sub RC_FetchTracks(ids as Object)
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onRemoteTracks")
    task.request = { op: "tracks", ids: ids }
    task.control = "run"
    if m.rcTasks = invalid then m.rcTasks = []
    m.rcTasks.Push(task)
end sub

sub onRemoteTracks(event as Object)
    res = event.GetData()
    if not res.ok or not RM_IsArr(res.data) then return
    byId = PL_Map()
    for each t in res.data
        byId[t.id] = t
    end for
    changed = false
    for i = 0 to m.queue.Count() - 1
        info = byId.Lookup(m.queue[i].id)
        if info <> invalid and m.queue[i].name = "" then
            m.queue[i] = info
            changed = true
            if i = m.index then
                m.miniId = ""
                if m.startedId = info.id then RM_AddRecent(info)
                m.player.favorite = RM_IsFavorite(info)
                PL_LoadColor(info)
            end if
        end if
    end for
    if changed then
        PL_PublishQueue()
        PL_Publish()
    end if
end sub

' ---------------------------------------------------------------- avisos al celular

function RC_StateName() as String
    if m.status = "playing" then return "playing"
    if m.status = "paused" then return "paused"
    if m.status = "loading" or m.status = "buffering" then return "buffering"
    return "stopped"
end function

' Llamado en cada publicación del estado: avisa solo si cambió algo que el celular muestra.
sub RC_StateChanged()
    if m.replyUrl = "" then return
    track = PL_Current()
    id = ""
    name = ""
    if track <> invalid then
        id = track.id
        name = track.name
    end if
    key = RC_StateName() + "|" + m.index.ToStr() + "|" + id + "|" + name
    if key = m.rcKey then return
    m.rcKey = key
    RC_Notify()
    if RC_StateName() = "playing" then
        m.stateTimer.control = "start"
    else
        m.stateTimer.control = "stop"
    end if
end sub

sub onStateTimer()
    if m.replyUrl <> "" and RC_StateName() = "playing" then RC_Notify()
end sub

sub RC_Notify()
    if m.replyUrl = "" then return
    track = PL_Current()
    body = RM_J(["state", RC_StateName(), "index", m.index, "id", "", "name", "", "artists", "", "position_ms", Int(m.position * 1000), "duration_ms", 0, "device", m.deviceName])
    if track <> invalid then
        body["id"] = track.id
        body["name"] = track.name
        body["artists"] = track.artists
        d = m.duration
        if d <= 0 then d = RM_Num(track, ["duration"]) / 1000.0
        body["duration_ms"] = Int(d * 1000)
    end if
    m.notifier.post = { url: m.replyUrl + "/api/tv-state", body: FormatJson(body) }
end sub
