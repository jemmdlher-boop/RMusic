' RMusic para Roku: cola de reproducción y audio (por el nodo Video de la escena, oculto salvo con videoclip).
'
' Cada canción pasa por PrepareTask: coincidencia en YouTube Music y enlace VISIONOS (AAC itag 140).
' El nodo Audio de Roku no acepta ese MP4 fragmentado, así que se reproduce como DASH (manifiesto
' en tmp:/, segmentos con rango acotado: googlevideo frena las lecturas sin rango). Si falla se
' prueban el archivo descargado por bloques, el enlace directo y otros candidatos (itag 18).
' La siguiente canción se deja preparada.

sub PL_Init()
    m.queue = []
    m.original = invalid
    m.index = -1
    m.shuffle = false
    m.repeat = "off"
    m.status = "idle"
    m.message = ""
    m.progress = 0.0
    m.position = 0.0
    m.duration = 0.0
    m.videoId = ""
    m.attempt = 0
    m.token = 0
    m.prepTask = invalid
    m.prefetchTask = invalid
    m.prefetchId = ""
    m.prepared = PL_Map()
    m.startedId = ""
    m.miniId = ""
    m.pendingSeek = -1
    m.currentRes = invalid
    ' Todo suena por el nodo Video (oculto salvo con videoclip): el nodo Audio de Roku no acepta
    ' el MP4 fragmentado de YouTube, el reproductor de video sí (como DASH).
    m.video = m.top.FindNode("bgVideo")
    m.localServer = CreateObject("roSGNode", "LocalServer")
    m.localServer.control = "run"
    m.video.notificationInterval = 0.5
    m.video.ObserveField("state", "onVideoState")
    m.video.ObserveField("position", "onVideoPosition")
    m.media = m.video
    m.audio.notificationInterval = 0.5
    m.audio.ObserveField("state", "onAudioState")
    m.audio.ObserveField("position", "onAudioPosition")
    m.fileAttempt = 0
    m.errorTimer.ObserveField("fire", "onErrorTimer")
    m.startTimer.ObserveField("fire", "onStartTimer")
    m.clipTimer.ObserveField("fire", "onClipTimer")
    m.waitTimer.ObserveField("fire", "onWaitTimer")
    m.saveTimer.ObserveField("fire", "onSaveTimer")
    m.saveTimer.control = "start"
    m.radioTask = invalid
    m.clipReady = PL_Map()
    m.clipTasks = PL_Map()
    m.waitingClip = false
    m.pendingAudio = invalid
    m.clipDual = false
    m.dualBroken = false
    m.videoWanted = true
    m.videoBroken = false
    m.videoFails = 0
    m.clipState = ""
    m.clipTask = invalid
    m.clipCache = PL_Map()
    m.colors = PL_Map()
    m.color = ""
    m.colorTask = invalid
end sub

' Los id de Spotify distinguen mayúsculas: los mapas también.
function PL_Map() as Object
    aa = {}
    aa.SetModeCaseSensitive()
    return aa
end function

function PL_HasQueue() as Boolean
    return m.queue.Count() > 0 and m.index >= 0
end function

function PL_Current() as Dynamic
    if m.index >= 0 and m.index < m.queue.Count() then return m.queue[m.index]
    return invalid
end function

function PL_QueueState() as Object
    return { queue: m.queue, index: m.index }
end function

' Intentos por canción: DASH (segmentos con rango), archivo descargado, enlace directo; luego
' los demás candidatos (otra grabación o el itag 18 de ANDROID, que es MP4 normal).
function PL_Attempts() as Object
    ' DASH del AAC (itag 140) de la mejor grabación; si falla, el siguiente candidato (itag 18 de
    ' ANDROID, MP4 normal que el reproductor lee directo) y luego otra grabación.
    return [{ mode: "dash", skip: 0 }, { mode: "dash", skip: 1 }, { mode: "dash", skip: 2 }]
end function

' ---------------------------------------------------------------- estado hacia la interfaz

sub PL_Publish()
    track = PL_Current()
    state = {
        track: track, index: m.index, count: m.queue.Count(), status: m.status, message: m.message,
        progress: m.progress, position: m.position, duration: m.duration, shuffle: m.shuffle,
        repeat: m.repeat, videoId: m.videoId, clip: m.clipState, color: m.color
    }
    if m.playerOpen then m.player.state = state
    RC_StateChanged()
    updateAmbient(track, m.color)
    ' Mini reproductor del menú lateral
    if track <> invalid then
        updateMini()
        if m.miniId <> track.id or m.barTitle.text <> track.name then
            m.miniId = track.id
            m.barCover.uri = track.cover
            m.barTitle.text = track.name
            m.barArtist.text = track.artists
            m.miniCover.uri = track.cover.Replace("ab67616d00004851", "ab67616d00001e02")
            m.miniTitle.text = track.name
            m.miniArtist.text = track.artists
        end if
        if m.status = "playing" then
            m.miniIcon.uri = "pkg:/images/ic_play.png"
        else if m.status = "paused" then
            m.miniIcon.uri = "pkg:/images/ic_pause.png"
        else
            m.miniIcon.uri = "pkg:/images/ic_note.png"
        end if
        d = m.duration
        if d <= 0 then d = RM_Num(track, ["duration"]) / 1000.0
        pct = 0.0
        if d > 0 then pct = m.position / d
        if pct > 1 then pct = 1
        barW = Int(306 * pct)
        m.barFill.visible = barW > 0
        if barW > 0 then m.barFill.width = barW
        ' El ecualizador de la tarjeta baila solo mientras suena.
        if m.status = "playing" then
            if m.barEqAnim.state <> "running" then m.barEqAnim.control = "start"
        else if m.barEqAnim.state = "running" then
            m.barEqAnim.control = "pause"
        end if
        miniW = Int(232 * pct)
        m.miniFill.visible = miniW > 0
        if miniW > 0 then m.miniFill.width = miniW
    else
        updateMini()
    end if
end sub

sub PL_PublishQueue()
    if m.roots.DoesExist("queue") then m.roots.queue.queueState = PL_QueueState()
end sub

sub PL_RefreshFavorite()
    track = PL_Current()
    if track <> invalid then m.player.favorite = RM_IsFavorite(track)
end sub

sub PL_SetStatus(status as String, message = "" as String)
    m.status = status
    m.message = message
    PL_Publish()
end sub

' ---------------------------------------------------------------- cola

sub PL_PlayList(tracks as Object, index as Integer, shuffle as Boolean)
    if tracks.Count() = 0 then return
    list = []
    for each t in tracks
        list.Push(t)
    end for
    if index < 0 or index >= list.Count() then index = 0
    m.original = invalid
    m.shuffle = shuffle
    if shuffle then
        m.original = list
        first = list[Int(Rnd(list.Count())) - 1]
        if index > 0 then first = list[index]
        rest = []
        for each t in list
            if t.id <> first.id then rest.Push(t)
        end for
        list = [first]
        list.Append(PL_Shuffled(rest))
        index = 0
    end if
    m.queue = list
    m.prepared = PL_Map()
    PL_PublishQueue()
    PL_PlayIndex(index)
end sub

function PL_Shuffled(list as Object) as Object
    out = []
    for each t in list
        out.Push(t)
    end for
    for i = out.Count() - 1 to 1 step -1
        j = Rnd(i + 1) - 1
        tmp = out[i]
        out[i] = out[j]
        out[j] = tmp
    end for
    return out
end function

sub PL_PlayNext(track as Object)
    if not PL_HasQueue() then
        PL_PlayList([track], 0, false)
        return
    end if
    rebuilt = []
    for i = 0 to m.queue.Count() - 1
        rebuilt.Push(m.queue[i])
        if i = m.index then rebuilt.Push(track)
    end for
    m.queue = rebuilt
    if m.original <> invalid then m.original.Push(track)
    PL_PublishQueue()
    PL_Publish()
    PL_Prefetch()
end sub

sub PL_Enqueue(track as Object)
    if not PL_HasQueue() then
        PL_PlayList([track], 0, false)
        return
    end if
    m.queue.Push(track)
    if m.original <> invalid then m.original.Push(track)
    PL_PublishQueue()
    PL_Publish()
end sub

sub PL_Remove(index as Integer)
    if index < 0 or index >= m.queue.Count() then return
    removed = m.queue[index]
    rebuilt = []
    for i = 0 to m.queue.Count() - 1
        if i <> index then rebuilt.Push(m.queue[i])
    end for
    m.queue = rebuilt
    if m.original <> invalid then
        kept = []
        for each t in m.original
            if t.id <> removed.id then kept.Push(t)
        end for
        m.original = kept
    end if
    if m.queue.Count() = 0 then
        PL_Stop()
        m.index = -1
        PL_PublishQueue()
        PL_Publish()
        return
    end if
    if index < m.index then
        m.index = m.index - 1
        PL_PublishQueue()
        PL_Publish()
    else if index = m.index then
        if m.index >= m.queue.Count() then m.index = m.queue.Count() - 1
        PL_PublishQueue()
        PL_PlayIndex(m.index)
    else
        PL_PublishQueue()
        PL_Publish()
    end if
end sub

sub PL_ToggleShuffle()
    current = PL_Current()
    if current = invalid then return
    if m.shuffle then
        ' Vuelve al orden original, en la canción que suena.
        if m.original <> invalid then
            m.queue = m.original
            for i = 0 to m.queue.Count() - 1
                if m.queue[i].id = current.id then m.index = i
            end for
        end if
        m.original = invalid
        m.shuffle = false
    else
        m.original = []
        for each t in m.queue
            m.original.Push(t)
        end for
        rest = []
        for i = 0 to m.queue.Count() - 1
            if i <> m.index then rest.Push(m.queue[i])
        end for
        m.queue = [current]
        m.queue.Append(PL_Shuffled(rest))
        m.index = 0
        m.shuffle = true
    end if
    PL_PublishQueue()
    PL_Publish()
    PL_Prefetch()
end sub

' ---------------------------------------------------------------- reproducción

sub PL_Stop()
    m.token = m.token + 1
    PL_CancelPrepare()
    PL_StopVideo()
    m.video.control = "stop"
    m.audio.control = "stop"
    m.status = "idle"
    PL_Publish()
end sub

sub PL_CancelPrepare()
    if m.prepTask <> invalid then
        m.prepTask.UnobserveField("result")
        m.prepTask.UnobserveField("progress")
        ' La precarga adoptada se deja terminar: su archivo puede servir después.
        if m.prepTask.request.purpose <> "prefetch" then m.prepTask.cancel = true
        m.prepTask = invalid
    end if
end sub

sub PL_PlayIndex(index as Integer)
    if index < 0 or index >= m.queue.Count() then return
    m.errorTimer.control = "stop"
    m.startTimer.control = "stop"
    m.token = m.token + 1
    PL_CancelPrepare()
    PL_StopVideo()
    m.video.control = "stop"
    m.audio.control = "stop"
    m.media = m.video
    m.fileAttempt = 0
    m.index = index
    m.attempt = 0
    m.position = 0
    m.duration = 0
    m.progress = 0
    m.videoId = ""
    m.startedId = ""
    m.pendingSeek = -1
    m.waitingClip = false
    m.pendingAudio = invalid
    m.currentRes = invalid
    m.waitTimer.control = "stop"
    track = m.queue[index]
    m.player.favorite = RM_IsFavorite(track)
    PL_LoadColor(track)
    PL_PublishQueue()
    if RM_Str(track, ["source"]) = "file" then
        ' Canción guardada en el teléfono: la sirve el celular, no hace falta YouTube.
        PL_StartFile(track)
        return
    end if
    if PL_ClipWanted(track) then
        clip = PL_ReadyClip(track.id)
        if clip <> invalid then
            ' Videoclip ya encontrado (precargado): directo al video, sin pasar por la portada.
            PL_StartClipDirect(clip)
            PL_PrepareFallback(track)
            return
        end if
        cached = m.clipCache.Lookup(track.id)
        if not (RM_IsStr(cached) and cached = "none") then
            ' Aún no se sabe: se busca a la vez que se prepara el audio.
            PL_RequestClip(track)
            m.waitingClip = true
            m.clipState = "waiting"
            m.waitTimer.control = "start"
        end if
    end if
    ready = m.prepared.Lookup(track.id)
    if RM_IsAA(ready) then
        if m.waitingClip then
            m.pendingAudio = ready
            m.currentRes = ready
            PL_SetStatus("loading", "Buscando el videoclip…")
        else
            PL_StartAudio(ready)
        end if
    else if m.prefetchTask <> invalid and m.prefetchId = track.id then
        ' La precarga de esta canción ya está en marcha: se adopta.
        m.prepTask = m.prefetchTask
        m.prefetchTask = invalid
        m.prefetchId = ""
        m.prepTask.UnobserveField("result")
        m.prepTask.ObserveField("result", "onPrepared")
        m.prepTask.ObserveField("progress", "onPrepProgress")
        PL_SetStatus("loading", "Preparando el audio…")
    else
        PL_StartPrepare()
    end if
end sub

sub PL_StartPrepare()
    track = PL_Current()
    if track = invalid then return
    attempts = PL_Attempts()
    a = attempts[m.attempt]
    PL_CancelPrepare()
    m.progress = 0
    if m.attempt = 0 then
        PL_SetStatus("loading", "Buscando la canción en YouTube Music…")
    else
        PL_SetStatus("loading", "Probando otra fuente de audio…")
    end if
    task = CreateObject("roSGNode", "PrepareTask")
    task.ObserveField("result", "onPrepared")
    task.ObserveField("progress", "onPrepProgress")
    task.request = { track: track, skip: a.skip, mode: a.mode, token: m.token, purpose: "play" }
    task.control = "run"
    m.prepTask = task
end sub

sub onPrepProgress(event as Object)
    if m.prepTask = invalid then return
    m.progress = event.GetData()
    m.message = "Descargando el audio… " + Int(m.progress * 100).ToStr() + " %"
    PL_Publish()
end sub

sub onPrepared(event as Object)
    res = event.GetData()
    task = m.prepTask
    m.prepTask = invalid
    current = PL_Current()
    if current = invalid or res.id <> current.id then return
    if res.ok then
        if res.kind = "file" then m.prepared[res.id] = res
        if m.clipState = "starting" or m.clipState = "on" then
            ' Ya suena el videoclip: este audio queda de respaldo (modo audio o fallo del clip).
            m.currentRes = res
            return
        end if
        if m.waitingClip then
            m.pendingAudio = res
            m.currentRes = res
            PL_ResolveWait(false)
            return
        end if
        PL_StartAudio(res)
    else
        if m.clipState = "starting" or m.clipState = "on" then return
        PL_NextAttempt(RM_Str(res, ["error"]))
    end if
end sub

sub PL_NextAttempt(reason as String)
    m.attempt = m.attempt + 1
    if m.attempt < PL_Attempts().Count() and reason <> "No hay una coincidencia fiable en YouTube Music" then
        print "RMusic: intento "; m.attempt; " tras: "; reason
        PL_StartPrepare()
        return
    end if
    m.video.control = "stop"
    PL_SetStatus("error", "No se pudo reproducir: " + reason)
    if m.index < m.queue.Count() - 1 or m.repeat = "all" then m.errorTimer.control = "start"
end sub

sub onStartTimer()
    track = PL_Current()
    if m.status = "loading" and track <> invalid and RM_Str(track, ["source"]) = "file" then
        PL_FileFailed("el archivo no empezó a sonar")
        return
    end if
    if m.status = "loading" and track <> invalid and m.prepTask = invalid then
        m.video.control = "stop"
        PL_NextAttempt("el audio no empezó a sonar")
    end if
end sub

sub onErrorTimer()
    if m.status = "error" then PL_Next(true)
end sub

' Carga en el nodo Video el audio preparado: DASH (tmp:/*.mpd), archivo (tmp:/*.m4a) o enlace.
sub PL_StartAudio(res as Object)
    track = PL_Current()
    content = CreateObject("roSGNode", "ContentNode")
    content.url = PL_PlayableUrl(res.url)
    if res.kind = "dash" then
        content.streamFormat = "dash"
    else
        content.streamFormat = "mp4"
    end if
    content.title = track.name
    content.HDPosterUrl = track.cover
    if res.kind <> "file" then
        content.HttpHeaders = ["User-Agent:" + res.ua]
        content.HttpCertificatesFile = "common:/certs/ca-bundle.crt"
    end if
    if m.pendingSeek > 0 then content.PlayStart = Int(m.pendingSeek)
    m.pendingSeek = -1
    m.videoId = RM_Str(res, ["videoId"])
    m.currentRes = res
    m.progress = 0
    m.clipTimer.control = "stop"
    PL_CoverGeometry(0, 0)
    m.media = m.video
    m.startTimer.duration = 25
    m.video.content = content
    m.video.control = "play"
    print "RMusic: reproduciendo "; res.kind; " "; Left(content.url, 90)
    ' Si el reproductor se queda cargando se pasa al siguiente intento en vez de esperar siempre.
    m.startTimer.control = "stop"
    m.startTimer.control = "start"
    PL_SetStatus("loading", "Cargando el audio…")
end sub

sub PL_Next(auto as Boolean)
    if not PL_HasQueue() then return
    if m.index < m.queue.Count() - 1 then
        PL_PlayIndex(m.index + 1)
    else if m.repeat = "all" then
        PL_PlayIndex(0)
    else if auto then
        PL_StopVideo()
        m.video.control = "stop"
        m.audio.control = "stop"
        m.position = 0
        PL_SetStatus("idle", "")
    else
        toast("Es la última canción de la cola")
    end if
end sub

sub PL_Prev()
    if not PL_HasQueue() then return
    if m.position > 5 or m.index = 0 then
        PL_SeekTo(0)
    else
        PL_PlayIndex(m.index - 1)
    end if
end sub

sub PL_SeekTo(seconds as Dynamic)
    if m.status = "playing" or m.status = "paused" or m.status = "buffering" then
        if seconds < 0 then seconds = 0
        if m.duration > 0 and seconds > m.duration - 1 then seconds = m.duration - 1
        m.media.seek = seconds
        m.position = seconds
        PL_Publish()
    end if
end sub

sub PL_Command(a as Object)
    cmd = a.cmd
    if cmd = "toggle" then
        if m.status = "playing" or m.status = "buffering" then
            m.media.control = "pause"
        else if m.status = "paused" then
            m.media.control = "resume"
        else if PL_HasQueue() and m.status <> "loading" then
            PL_PlayIndex(m.index)
        end if
    else if cmd = "pause" then
        if m.status = "playing" or m.status = "buffering" then m.media.control = "pause"
    else if cmd = "resume" then
        if m.status = "paused" then
            m.media.control = "resume"
        else if PL_HasQueue() and (m.status = "idle" or m.status = "error") then
            PL_PlayIndex(m.index)
        end if
    else if cmd = "mode" then
        PL_ToggleVideoMode()
    else if cmd = "zoom" then
        if m.clipState = "on" then PL_CycleZoom()
    else if cmd = "next" then
        PL_Next(false)
    else if cmd = "prev" then
        PL_Prev()
    else if cmd = "ffwd" then
        PL_SeekTo(m.position + 10)
    else if cmd = "rew" then
        PL_SeekTo(m.position - 10)
    else if cmd = "shuffle" then
        PL_ToggleShuffle()
    else if cmd = "repeat" then
        if m.repeat = "off" then
            m.repeat = "all"
        else if m.repeat = "all" then
            m.repeat = "one"
        else
            m.repeat = "off"
            PL_MaybeRadio()
        end if
        PL_Publish()
    end if
end sub

' ---------------------------------------------------------------- precarga y limpieza

' Prepara la siguiente canción (enlace y manifiesto DASH: es rápido y no descarga nada).
sub PL_Prefetch()
    nextIndex = m.index + 1
    if nextIndex >= m.queue.Count() then
        if m.repeat <> "all" or m.queue.Count() < 2 then return
        nextIndex = 0
    end if
    track = m.queue[nextIndex]
    if RM_Str(track, ["source"]) = "file" then return
    if PL_ClipWanted(track) then PL_RequestClip(track)
    if m.prepared.DoesExist(track.id) or (m.prefetchTask <> invalid and m.prefetchId = track.id) then return
    if m.prefetchTask <> invalid then
        m.prefetchTask.UnobserveField("result")
        m.prefetchTask.cancel = true
    end if
    mode = "dash"
    task = CreateObject("roSGNode", "PrepareTask")
    task.ObserveField("result", "onPrefetched")
    task.request = { track: track, skip: 0, mode: mode, token: -1, purpose: "prefetch" }
    task.control = "run"
    m.prefetchTask = task
    m.prefetchId = track.id
end sub

sub onPrefetched(event as Object)
    res = event.GetData()
    if res.ok and (res.kind = "file" or res.kind = "dash") then m.prepared[res.id] = res
    if res.id = m.prefetchId then
        m.prefetchTask = invalid
        m.prefetchId = ""
    end if
end sub

' Borra de tmp:/ los manifiestos y audios que ya no son la canción actual ni la siguiente
' (lo hace la tarea del servidor local: roFileSystem no se puede usar en la interfaz).
sub PL_Cleanup()
    keep = []
    current = PL_Current()
    if current <> invalid then keep.Push(current.id)
    if m.index + 1 < m.queue.Count() then keep.Push(m.queue[m.index + 1].id)
    if m.prefetchId <> "" then keep.Push(m.prefetchId)
    m.localServer.cleanup = keep
    ' Los manifiestos de clips de otras canciones se borran: se olvidan también.
    stale = []
    for each id in m.clipReady
        if not RM_Contains(keep, id) then stale.Push(id)
    end for
    for each id in stale
        m.clipReady.Delete(id)
    end for
end sub

' URL que el reproductor sí puede abrir para un archivo de tmp:/ (servidor local).
function PL_PlayableUrl(url as String) as String
    if Left(url, 5) <> "tmp:/" then return url
    portNumber = m.localServer.port
    if portNumber <= 0 then return url
    return "http://127.0.0.1:" + portNumber.ToStr() + "/" + Mid(url, 6)
end function

' ---------------------------------------------------------------- videoclip de fondo

sub PL_StopVideo()
    if m.clipDual then
        m.syncTimer.control = "stop"
        m.video.control = "stop"
        m.clipDual = false
    end if
    if m.clipTask <> invalid then
        m.clipTask.UnobserveField("result")
        m.clipTask = invalid
    end if
    m.clipTimer.control = "stop"
    m.video.visible = false
    m.clipState = ""
    m.player.videoShown = false
end sub

' Busca el videoclip oficial de la canción que acaba de empezar (si el ajuste lo permite).
sub PL_MaybeVideo()
    track = PL_Current()
    if track = invalid or not RM_Settings().video or not m.videoWanted or m.videoBroken then return
    ' Canción del teléfono: Roku no reproduce dos cosas a la vez, así que el clip suena con el
    ' audio de la misma canción en YouTube (solo si dura lo mismo que el archivo).
    if m.clipState <> "" then return
    cached = m.clipCache.Lookup(track.id)
    if RM_IsStr(cached) and cached = "none" then
        m.clipState = "none"
        PL_Publish()
        return
    end if
    if RM_Str(track, ["source"]) <> "file" then
        clip = PL_ReadyClip(track.id)
        if clip <> invalid then
            PL_SwitchToClip(clip)
        else
            m.clipState = "searching"
            PL_RequestClip(track)
            PL_Publish()
        end if
        return
    end if
    m.clipState = "searching"
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onClipFound")
    task.request = { op: "musicVideo", track: track, recordingId: m.videoId, path: "tmp:/rm_" + track.id + "_mv" + m.token.ToStr() + ".mpd", tag: m.token }
    task.control = "run"
    m.clipTask = task
    PL_Publish()
end sub

sub onClipFound(event as Object)
    res = event.GetData()
    m.clipTask = invalid
    track = PL_Current()
    if track = invalid or res.id <> track.id or res.tag <> m.token or m.clipState <> "searching" then return
    found = false
    if res.ok then found = RM_True(res.data.ok)
    if not found then
        if res.ok then m.clipCache[track.id] = "none"
        print "RMusic videoclip: no hay ("; RM_Str(res, ["error"]); RM_Str(res, ["data", "reason"]); ")"
        m.clipState = "none"
        PL_Publish()
        return
    end if
    if m.status <> "playing" then
        ' En pausa o cargando no se cambia el contenido: se intenta con la siguiente.
        m.clipState = ""
        PL_Publish()
        return
    end if
    PL_SwitchToClip(res.data)
end sub

' Pasa del audio solo al videoclip en el punto actual de la canción.
sub PL_SwitchToClip(clip as Object)
    track = PL_Current()
    if track = invalid then return
    print "RMusic videoclip: "; clip.clipId; " itag "; clip.itag
    if RM_Str(track, ["source"]) = "file" then
        ' El audio del teléfono se detiene: desde aquí suenan juntos clip y audio de YouTube.
        m.fileResumeAt = m.audio.position
        m.audio.control = "stop"
        m.media = m.video
    end if
    content = CreateObject("roSGNode", "ContentNode")
    content.url = PL_PlayableUrl(clip.url)
    content.streamFormat = "dash"
    content.HttpHeaders = ["User-Agent:" + clip.ua]
    content.HttpCertificatesFile = "common:/certs/ca-bundle.crt"
    content.title = track.name
    content.PlayStart = Int(m.position + 1)
    m.clipResumeAt = m.position
    PL_CoverGeometry(RM_Num(clip, ["width"]), RM_Num(clip, ["height"]), RM_Num(clip, ["barTop"]), RM_Num(clip, ["barBottom"]))
    m.video.content = content
    m.video.control = "play"
    m.clipState = "starting"
    m.clipTimer.control = "start"
    PL_SetStatus("buffering", "Cargando el videoclip…")
end sub

sub onClipTimer()
    if m.clipState = "starting" then PL_VideoFailed()
end sub

' El clip no arrancó o falló: vuelve solo el audio donde iba.
sub PL_VideoFailed()
    track = PL_Current()
    resumeAt = m.clipResumeAt
    if m.clipState = "on" then resumeAt = m.video.position
    m.clipTimer.control = "stop"
    m.video.control = "stop"
    m.video.visible = false
    m.player.videoShown = false
    m.clipState = "none"
    if track <> invalid then m.clipCache[track.id] = "none"
    m.videoFails = m.videoFails + 1
    if m.videoFails >= 2 and not m.videoBroken then
        ' Dos fallos seguidos: este Roku no puede con el clip, no se insiste en esta sesión.
        m.videoBroken = true
        toast("Este Roku no pudo mostrar el videoclip: sigue solo el audio")
    end if
    if track <> invalid and RM_Str(track, ["source"]) = "file" then
        PL_ResumeFile(track, resumeAt)
        m.clipState = "none"
    else if m.currentRes <> invalid then
        m.pendingSeek = resumeAt
        PL_StartAudio(m.currentRes)
        m.clipState = "none"
    else if track <> invalid then
        ' El clip empezó directo y el audio de respaldo aún no estaba: se prepara ahora.
        m.pendingSeek = resumeAt
        PL_StartPrepare()
        m.clipState = "none"
    end if
    PL_Publish()
end sub

' Botón Audio / Vídeo del reproductor.
sub PL_ToggleVideoMode()
    track = PL_Current()
    if track = invalid then return
    if m.clipDual and (m.clipState = "on" or m.clipState = "starting") then
        ' Canción del teléfono: el audio no cambia, solo se quita la imagen.
        PL_StopVideo()
        m.videoWanted = false
        m.clipState = "off"
        toast("Modo audio")
        PL_Publish()
        return
    end if
    if m.clipState = "on" or m.clipState = "starting" or m.clipState = "searching" then
        resumeAt = m.position
        if m.clipState = "on" then resumeAt = m.video.position
        wasClip = m.clipState <> "searching"
        PL_StopVideo()
        m.videoWanted = false
        if wasClip and RM_Str(track, ["source"]) = "file" then
            PL_ResumeFile(track, resumeAt)
        else if wasClip and m.currentRes <> invalid then
            m.pendingSeek = resumeAt
            PL_StartAudio(m.currentRes)
        else if wasClip then
            m.pendingSeek = resumeAt
            PL_StartPrepare()
        end if
        m.clipState = "off"
        toast("Modo audio")
        PL_Publish()
        return
    end if
    if not RM_Settings().video then
        toast("Activa «Videoclip de fondo» en Ajustes")
        return
    end if
    m.videoWanted = true
    m.videoBroken = false
    m.videoFails = 0
    m.clipCache.Delete(track.id)
    m.clipState = ""
    if m.status <> "playing" then
        toast("El videoclip aparecerá cuando la canción esté sonando")
        return
    end if
    toast("Buscando el videoclip oficial…")
    PL_MaybeVideo()
end sub

sub PL_UpdateVideoVisibility()
    m.video.visible = m.playerOpen and m.clipState = "on"
end sub

' ---------------------------------------------------------------- color dinámico

sub PL_LoadColor(track as Object)
    m.color = ""
    if not RM_Settings().dyncolor then return
    if RM_Str(track, ["color"]) <> "" then
        m.color = track.color
        return
    end if
    albumId = RM_Str(track, ["album_id"])
    if albumId = "" then return
    cached = m.colors.Lookup(albumId)
    if RM_IsStr(cached) then
        m.color = cached
        return
    end if
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onColor")
    task.request = { op: "color", id: track.id, albumId: albumId, tag: albumId }
    task.control = "run"
    m.colorTask = task
end sub

sub onColor(event as Object)
    res = event.GetData()
    if not res.ok then return
    m.colors[res.tag] = res.color
    track = PL_Current()
    if track <> invalid and track.id = res.id then
        m.color = res.color
        PL_Publish()
    end if
end sub

' Un ajuste visual cambió en la pantalla de Ajustes.
sub PL_SettingsChanged(id as String)
    settings = RM_Settings()
    if id = "smooth" then
        m.global.smooth = settings.smooth
    else if id = "video" then
        if not settings.video and (m.clipState = "on" or m.clipState = "starting" or m.clipState = "searching") then
            PL_ToggleVideoMode()
            m.videoWanted = true
        end if
    else if id = "dyncolor" then
        track = PL_Current()
        if track <> invalid then PL_LoadColor(track)
    end if
    m.player.settingsVersion = m.player.settingsVersion + 1
    m.ambQuick = ""
    PL_Publish()
end sub

' Tamaño del nodo Video para que el clip llene los 1920x1080: el reproductor mantiene la proporción
' dentro de su recuadro, así que se agranda el recuadro hasta que la imagen útil (sin las franjas de
' cine medidas) cubra la pantalla, y se recorta lo que sobra. Modos (flecha Abajo en modo Vídeo):
' "llenar" (automático), "cine" (supone franjas 2.35:1 aunque no se hayan medido) y "original".
sub PL_CoverGeometry(w as Dynamic, h as Dynamic, top = 0.0 as Dynamic, bottom = 0.0 as Dynamic)
    m.clipGeometry = { w: w, h: h, top: top, bottom: bottom }
    mode = m.zoomMode
    if mode = invalid then mode = "llenar"
    boxW = 1920.0
    boxH = 1080.0
    x = 0.0
    y = 0.0
    if w > 0 and h > 0 and mode <> "original" then
        if mode = "cine" and top + bottom < 0.05 then
            ' 2.35:1 dentro de 16:9 deja ~12,8 % arriba y abajo.
            useful = (w / h) / 2.35
            if useful < 1 then
                top = (1 - useful) / 2
                bottom = top
            end if
        end if
        usefulH = h * (1 - top - bottom)
        scale = 1920.0 / w
        if 1080.0 / usefulH > scale then scale = 1080.0 / usefulH
        ' Sin recortar más del 40 % de la imagen útil.
        maxScale = 1920.0 / w * 1.7
        if 1080.0 / h * 1.7 > maxScale then maxScale = 1080.0 / h * 1.7
        if scale > maxScale then scale = maxScale
        boxW = w * scale
        boxH = h * scale
        x = (1920 - boxW) / 2
        y = 540 - boxH * (top + (1 - top - bottom) / 2)
    end if
    m.video.width = Int(boxW + 0.5)
    m.video.height = Int(boxH + 0.5)
    m.video.translation = [Int(x), Int(y)]
    print "RMusic video ("; mode; "): recuadro "; Int(boxW); "x"; Int(boxH); " en "; Int(x); ","; Int(y); " para "; w; "x"; h; " franjas "; top; "/"; bottom
end sub

' Flecha Abajo en modo Vídeo: llenar -> cine -> original.
sub PL_CycleZoom()
    if m.zoomMode = invalid or m.zoomMode = "llenar" then
        m.zoomMode = "cine"
        toast("Video: recorte de cine")
    else if m.zoomMode = "cine" then
        m.zoomMode = "original"
        toast("Video: cuadro original")
    else
        m.zoomMode = "llenar"
        toast("Video: pantalla completa")
    end if
    g = m.clipGeometry
    if g <> invalid then PL_CoverGeometry(g.w, g.h, g.top, g.bottom)
end sub

sub onVideoState()
    onMediaState(m.video)
end sub

sub onAudioState()
    onMediaState(m.audio)
end sub

sub onVideoPosition()
    onMediaPosition(m.video)
end sub

sub onAudioPosition()
    onMediaPosition(m.audio)
end sub

' Estado del reproductor que suena (nodo Video para YouTube y videoclip; nodo Audio para los
' archivos del teléfono). Los avisos del otro nodo no cuentan.
sub onMediaState(node as Object)
    if not node.IsSameNode(m.media) then return
    st = node.state
    track = PL_Current()
    if track = invalid then return
    if st = "playing" then
        m.startTimer.control = "stop"
        m.clipTimer.control = "stop"
        if m.clipState = "starting" then
            ' El primer cuadro ya está: se muestra con el fundido.
            m.clipState = "on"
            m.videoFails = 0
            m.player.videoShown = true
            PL_UpdateVideoVisibility()
        end if
        m.status = "playing"
        m.message = ""
        if m.clipDual and m.clipState = "on" and m.video.state = "paused" then m.video.control = "resume"
        if node.duration > 0 then m.duration = node.duration
        if m.seekOnPlay <> invalid and m.seekOnPlay > 0 then
            node.seek = m.seekOnPlay
            m.seekOnPlay = invalid
        end if
        if m.startedId <> track.id then
            m.startedId = track.id
            if RM_Str(track, ["source"]) <> "file" then RM_AddRecent(track)
            PL_SaveQueue()
            PL_MaybeRadio()
            PL_Prefetch()
            PL_Cleanup()
            PL_MaybeVideo()
        end if
        PL_Publish()
    else if st = "paused" then
        PL_SetStatus("paused")
        PL_SaveQueue()
        if m.clipDual and m.clipState = "on" then m.video.control = "pause"
    else if st = "buffering" then
        if m.status <> "loading" then PL_SetStatus("buffering", "Cargando…")
    else if st = "finished" then
        if m.repeat = "one" then
            node.seek = 0
            node.control = "play"
        else
            PL_Next(true)
        end if
    else if st = "error" then
        print "RMusic reproductor: error "; node.errorCode; " "; node.errorMsg; " "; node.errorStr
        if m.clipState = "starting" or m.clipState = "on" then
            PL_VideoFailed()
        else if RM_Str(track, ["source"]) = "file" then
            PL_FileFailed(node.errorMsg)
        else
            m.prepared.Delete(track.id)
            PL_NextAttempt("el reproductor de Roku rechazó el audio (" + node.errorMsg + ")")
        end if
    end if
end sub

sub onMediaPosition(node as Object)
    if not node.IsSameNode(m.media) then return
    if m.status <> "playing" and m.status <> "paused" then return
    m.position = node.position
    if node.duration > 0 then m.duration = node.duration
    PL_Publish()
end sub

' ---------------------------------------------------------------- canciones del teléfono

function PL_FileFormat(format as String) as String
    f = LCase(format)
    if f = "m4a" or f = "mp4" or f = "aac" then return "mp4"
    if f = "mp3" or f = "flac" then return f
    if f = "wav" then return ""
    return "mp4"
end function

' Archivo servido por el celular en la red de la casa: primero el nodo Audio (MP3, FLAC, WAV y
' M4A no fragmentado); si lo rechaza, el nodo Video con la misma URL.
sub PL_StartFile(track as Object)
    useVideo = m.fileAttempt > 0
    content = CreateObject("roSGNode", "ContentNode")
    content.url = track.url
    content.streamFormat = PL_FileFormat(RM_Str(track, ["format"]))
    content.title = track.name
    content.HDPosterUrl = track.cover
    if m.pendingSeek > 0 then content.PlayStart = Int(m.pendingSeek)
    m.pendingSeek = -1
    m.videoId = ""
    m.currentRes = invalid
    m.clipState = ""
    if useVideo then
        PL_CoverGeometry(0, 0)
        m.media = m.video
    else
        m.media = m.audio
    end if
    m.media.content = content
    m.media.control = "play"
    print "RMusic: archivo del teléfono ("; content.streamFormat; ", nodo "; m.media.subtype(); ") "; track.url
    ' El celular puede tardar en convertir la canción la primera vez.
    m.startTimer.duration = 40
    m.startTimer.control = "stop"
    m.startTimer.control = "start"
    PL_SetStatus("loading", "Cargando desde el teléfono…")
end sub

sub PL_FileFailed(reason as String)
    m.audio.control = "stop"
    m.video.control = "stop"
    m.fileAttempt = m.fileAttempt + 1
    track = PL_Current()
    if m.fileAttempt < 2 and track <> invalid then
        print "RMusic: el archivo no sonó en el nodo Audio ("; reason; "); se prueba el nodo Video"
        PL_StartFile(track)
        return
    end if
    PL_SetStatus("error", "No se pudo reproducir el archivo del teléfono (" + reason + ")")
    if m.index < m.queue.Count() - 1 or m.repeat = "all" then m.errorTimer.control = "start"
end sub

' Salto al empezar a sonar (cola del teléfono que pide empezar a mitad de una canción).
sub PL_SeekWhenReady(seconds as Dynamic)
    m.seekOnPlay = seconds
end sub

' Vuelve a sonar el archivo del teléfono en el punto dado (tras el videoclip).
sub PL_ResumeFile(track as Object, seconds as Dynamic)
    m.video.control = "stop"
    m.fileAttempt = 0
    PL_SeekWhenReady(seconds)
    PL_StartFile(track)
    ' PL_StartFile deja el clip sin decidir; aquí ya se decidió.
    m.clipState = "off"
end sub

' ---------------------------------------------------------------- videoclip directo

function PL_ClipWanted(track as Dynamic) as Boolean
    if track = invalid or RM_Str(track, ["source"]) = "file" then return false
    return RM_Settings().video and m.videoWanted and not m.videoBroken
end function

' Videoclip ya encontrado para esta canción (sus enlaces valen unas horas: se usan hasta 3 h).
function PL_ReadyClip(id as String) as Dynamic
    entry = m.clipReady.Lookup(id)
    if entry = invalid then return invalid
    if RM_Now() - entry.at > 3 * 3600 then
        m.clipReady.Delete(id)
        return invalid
    end if
    return entry.clip
end function

' Busca el videoclip oficial de una canción (la actual o la siguiente) sin esperar a que suene.
sub PL_RequestClip(track as Object)
    id = track.id
    if PL_ReadyClip(id) <> invalid or m.clipTasks.DoesExist(id) then return
    cached = m.clipCache.Lookup(id)
    if RM_IsStr(cached) and cached = "none" then return
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onClipReady")
    task.request = { op: "musicVideo", track: track, recordingId: "", path: "tmp:/rm_" + id + "_mv.mpd", tag: id }
    task.control = "run"
    m.clipTasks[id] = task
end sub

sub onClipReady(event as Object)
    res = event.GetData()
    if not RM_IsAA(res) then return
    id = RM_Str(res, ["id"])
    m.clipTasks.Delete(id)
    found = false
    if res.ok then found = RM_True(res.data.ok)
    if found then
        m.clipReady[id] = { clip: res.data, at: RM_Now() }
    else if res.ok then
        m.clipCache[id] = "none"
    end if
    track = PL_Current()
    if track = invalid or track.id <> id then return
    if m.waitingClip then
        PL_ResolveWait(false)
    else if m.clipState = "searching" then
        if found and m.status = "playing" then
            PL_SwitchToClip(res.data)
        else
            m.clipState = "none"
            if found then m.clipState = ""
            PL_Publish()
        end if
    end if
end sub

sub onWaitTimer()
    PL_ResolveWait(true)
end sub

' Mientras se espera el clip: si llegó, video directo; si no hay (o tardó), el audio solo.
sub PL_ResolveWait(timedOut as Boolean)
    if not m.waitingClip then return
    track = PL_Current()
    if track = invalid then return
    clip = PL_ReadyClip(track.id)
    if clip <> invalid then
        m.waitingClip = false
        m.waitTimer.control = "stop"
        PL_StartClipDirect(clip)
        return
    end if
    cached = m.clipCache.Lookup(track.id)
    noClip = RM_IsStr(cached) and cached = "none"
    if noClip or timedOut then
        m.waitingClip = false
        m.waitTimer.control = "stop"
        ' Sin clip (o aún buscándolo): empieza con la portada; si el clip llega después, se cambia.
        if noClip then
            m.clipState = "none"
        else
            m.clipState = "searching"
        end if
        if m.pendingAudio <> invalid then
            res = m.pendingAudio
            m.pendingAudio = invalid
            keepState = m.clipState
            PL_StartAudio(res)
            m.clipState = keepState
        end if
        PL_Publish()
    end if
end sub

' Empieza la canción directamente con el videoclip (imagen y audio juntos en el DASH local).
sub PL_StartClipDirect(clip as Object)
    track = PL_Current()
    if track = invalid then return
    print "RMusic videoclip directo: "; clip.clipId; " itag "; clip.itag
    m.videoId = RM_Str(clip, ["recordingId"])
    content = CreateObject("roSGNode", "ContentNode")
    content.url = PL_PlayableUrl(clip.url)
    content.streamFormat = "dash"
    content.HttpHeaders = ["User-Agent:" + clip.ua]
    content.HttpCertificatesFile = "common:/certs/ca-bundle.crt"
    content.title = track.name
    seek = 0
    if m.pendingSeek > 0 then seek = m.pendingSeek
    m.pendingSeek = -1
    if seek > 0 then content.PlayStart = Int(seek)
    m.clipResumeAt = seek
    PL_CoverGeometry(RM_Num(clip, ["width"]), RM_Num(clip, ["height"]), RM_Num(clip, ["barTop"]), RM_Num(clip, ["barBottom"]))
    m.media = m.video
    m.video.content = content
    m.video.control = "play"
    m.clipState = "starting"
    m.clipTimer.control = "start"
    m.startTimer.control = "stop"
    PL_SetStatus("loading", "Cargando el videoclip…")
end sub

' Con el clip ya sonando, prepara también el audio solo (para el modo audio o si el clip falla).
sub PL_PrepareFallback(track as Object)
    ready = m.prepared.Lookup(track.id)
    if RM_IsAA(ready) then
        m.currentRes = ready
    else if m.prepTask = invalid then
        attempt = PL_Attempts()[0]
        task = CreateObject("roSGNode", "PrepareTask")
        task.ObserveField("result", "onPrepared")
        task.request = { track: track, skip: attempt.skip, mode: attempt.mode, token: m.token, purpose: "play" }
        task.control = "run"
        m.prepTask = task
    end if
end sub

' ---------------------------------------------------------------- cola guardada

sub PL_SaveQueue()
    if PL_HasQueue() then RM_SaveQueue(m.queue, m.index, m.position)
end sub

sub onSaveTimer()
    if m.status = "playing" then PL_SaveQueue()
end sub

' "Seguir escuchando": vuelve a la cola guardada, en la canción y el segundo donde iba.
sub PL_RestoreQueue(tracks as Object, index as Integer, position as Dynamic)
    PL_PlayList(tracks, index, false)
    if position > 3 then m.pendingSeek = position
end sub

' ---------------------------------------------------------------- radio

' Al empezar la última canción de la cola se piden canciones parecidas para que no pare.
sub PL_MaybeRadio()
    if m.radioTask <> invalid or m.repeat = "all" or m.index < m.queue.Count() - 1 then return
    if not RM_Settings().radio then return
    seeds = []
    i = m.queue.Count() - 1
    while i >= 0 and seeds.Count() < 3
        seeds.Push(m.queue[i])
        i = i - 1
    end while
    exclude = []
    for each t in m.queue
        exclude.Push(t.id)
    end for
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onRadio")
    task.request = { op: "radio", seeds: seeds, exclude: exclude }
    task.control = "run"
    m.radioTask = task
end sub

sub onRadio(event as Object)
    res = event.GetData()
    m.radioTask = invalid
    if not RM_IsAA(res) or not res.ok or not RM_IsArr(res.data) or res.data.Count() = 0 then
        print "RMusic radio: sin canciones ("; RM_Str(res, ["error"]); ")"
        return
    end if
    wasLast = PL_HasQueue() and m.index = m.queue.Count() - 1
    stopped = m.status = "idle"
    for each t in res.data
        m.queue.Push(t)
        if m.original <> invalid then m.original.Push(t)
    end for
    print "RMusic radio: +"; res.data.Count(); " canciones"
    toast("Radio: siguen " + res.data.Count().ToStr() + " canciones parecidas")
    PL_PublishQueue()
    PL_Publish()
    if wasLast and stopped then
        ' La cola ya había terminado mientras se buscaban: sigue con la primera nueva.
        PL_PlayIndex(m.index + 1)
    else
        PL_Prefetch()
    end if
end sub
