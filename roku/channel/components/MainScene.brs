sub init()
  ids = ["browse", "brand", "sideDivider", "sideBg", "navItems", "sideHint", "sideFooter", "heading", "subtitle", "status", "searchField", "searchBorder", "searchText", "feature", "featureArt", "featureKind", "featureTitle", "featureArtist", "rowsLayer", "detailLayer", "detailArt", "detailKind", "detailTitle", "detailMeta", "detailFav", "tracksLayer", "miniFocus", "miniProgress", "playingArt", "playingTitle", "playingArtist", "miniPlay", "fullPlayer", "fullBackdrop", "fullArt", "fullTitle", "fullArtist", "fullAlbum", "fullProgressBack", "fullProgress", "fullPosition", "fullDuration", "fullFocus", "fullPlay", "fullShuffle", "fullRepeat", "fullFavorite", "fullQueue", "queuePanel", "queueItems", "keyboardOverlay", "keyboardTitle", "keyboardText", "keyboardKeys", "audio", "warmTimer", "syncTimer"]
  for each id in ids
    m[id] = m.top.FindNode(id)
  end for
  m.audio.SetCertificatesFile("common:/certs/ca-bundle.crt")
  m.audio.InitClientCertificates()
  m.audio.ObserveField("state", "onAudioState")
  m.audio.ObserveField("position", "onAudioPosition")
  m.warmTimer.ObserveField("fire", "onWarmTimer")
  m.syncTimer.ObserveField("fire", "onSyncTimer")
  initPresentation()
  m.navNames = ["Inicio", "Buscar", "Biblioteca", "Playlists", "Álbumes", "Artistas", "Reproductor", "Conectar"]
  m.navSymbols = ["home", "search", "library", "playlist", "album", "artist", "player", "settings"]
  m.navOrder = [0,1,2,6,3,4,5,7]
  navPositions = [550,718,913,1448,1536,1624,1158,1712]
  navWidths = [158,185,235,78,78,78,280,78]
  m.navNodes = []
  for i = 0 to m.navNames.Count() - 1
    node = CreateObject("roSGNode", "NavItem")
    node.translation = [navPositions[i],60]
    node.navWidth = navWidths[i]
    node.compact = i = 3 or i = 4 or i = 5 or i = 7
    node.labelText = m.navNames[i]
    node.iconUri = "pkg:/images/nav-" + m.navSymbols[i] + ".png"
    m.navItems.AppendChild(node)
    m.navNodes.Push(node)
  end for
  m.keyChars = []
  for each letters in ["abcdefghij", "klmnopqrst", "uvwxyz0123", "456789./:-"]
    for i = 1 to Len(letters)
      m.keyChars.Push(Mid(letters, i, 1))
    end for
  end for
  m.keyChars.Push(" ")
  m.keyChars.Push("DEL")
  m.keyChars.Push("OK")
  m.keyNodes = []
  for i = 0 to m.keyChars.Count() - 1
    node = CreateObject("roSGNode", "KeyTile")
    if i < 40 then
      node.translation = [(i - Int(i / 10) * 10) * 91, Int(i / 10) * 83]
    else
      node.translation = [264 + (i - 40) * 182, 332]
    end if
    node.keyText = m.keyChars[i]
    m.keyboardKeys.AppendChild(node)
    m.keyNodes.Push(node)
  end for
  m.mode = "home"
  m.focusZone = "nav"
  m.lastContentZone = "cards"
  m.navIndex = 0
  m.selectedNav = 0
  m.rowIndex = 0
  m.colIndex = 0
  m.rowTop = 0
  m.rowOffsets = []
  m.visibleCards = []
  m.rows = []
  m.homeRows = []
  m.searchItems = []
  m.recent = []
  m.favorites = []
  m.detail = invalid
  m.detailTracks = []
  m.detailActionIndex = 0
  m.trackIndex = 0
  m.trackTop = 0
  m.miniIndex = 3
  m.fullIndex = 1
  m.queueCursor = 0
  m.queue = []
  m.queueIndex = -1
  m.currentTrack = invalid
  m.shuffle = false
  m.repeatMode = 0
  m.query = ""
  m.requestNumber = 0
  m.cloudRevision = invalid
  m.cloudState = {}
  deviceInfo = CreateObject("roDeviceInfo")
  m.deviceId = "roku-" + deviceInfo.GetChannelClientId()
  m.lastPlaybackEvent = ""
  m.syncLoadPending = false
  m.pendingRemotePlayback = invalid
  m.pendingRemotePlaying = invalid
  m.pendingRemotePosition = 0
  m.suppressPlaybackPublish = false
  m.currentStreamDirect = false
  m.directFallbackUsed = false
  m.directFallbackSeek = 0
  m.tasks = []
  ' The hosted bridge resolves extensions, artwork, lyrics and audio.  Keeping
  ' the complete path here makes the Roku channel independent from a PC on the
  ' local network.
  m.cloudBase = ReadAsciiFile("pkg:/service-url.txt").Trim()
  m.base = m.cloudBase
  registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
  saved = registry.Read("service")
  if saved <> invalid and (Left(saved, 8) = "https://" or Left(saved, 7) = "http://") then m.base = saved
  savedFavorites = registry.Read("favorites")
  if savedFavorites <> invalid and savedFavorites <> "" then
    parsed = ParseJson(savedFavorites)
    if parsed <> invalid then m.favorites = parsed
  end if
  m.top.SetFocus(true)
  initAccount()
  renderNav()
  renderBrowse()
  renderMini()
  request("health", "health", "", "")
  beginConnectDiscovery()
end sub

sub beginConnectDiscovery()
  if m.connectTask <> invalid then return
  m.status.text = "Buscando RMusic Connect en tu Wi-Fi..."
  m.connectTask = CreateObject("roSGNode", "ConnectDiscoveryTask")
  m.connectTask.ObserveField("response", "onConnectDiscovery")
  m.connectTask.control = "RUN"
end sub

sub onConnectDiscovery(event as Object)
  result = event.GetData()
  m.connectTask = invalid
  if result = invalid or not result.ok then
    if m.base = "" then m.base = m.cloudBase
    return
  end if
  m.base = result.device.url
  registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
  registry.Write("service", m.base)
  registry.Flush()
  m.status.text = "Conectando con " + result.device.name + "..."
  request("health", "health", "", "")
end sub

sub request(endpoint as String, tag as String, queryName as String, queryValue as String)
  if m.base = "" then return
  task = CreateObject("roSGNode", "ApiTask")
  m.requestNumber = m.requestNumber + 1
  task.id = "api_" + Str(m.requestNumber).Trim()
  task.endpoint = m.base + "/api/" + endpoint
  task.queryName = queryName
  task.queryValue = queryValue
  task.tag = tag
  task.ObserveField("response", "onApiResponse")
  m.tasks.Push(task)
  task.control = "RUN"
end sub

sub syncFromCloud()
  if m.syncLoadPending then return
  m.syncLoadPending = true
  request("sync", "sync-load", "profile", "default")
end sub

sub onSyncTimer()
  syncFromCloud()
end sub

sub syncToCloud()
  if m.cloudRevision = invalid then return
  m.cloudState.rokuFavorites = m.favorites
  task = CreateObject("roSGNode", "ApiTask")
  m.requestNumber = m.requestNumber + 1
  task.id = "api_" + Str(m.requestNumber).Trim()
  task.endpoint = m.base + "/api/sync?profile=default"
  task.tag = "sync-save"
  task.method = "PUT"
  task.body = FormatJson({ revision: m.cloudRevision, state: m.cloudState })
  task.ObserveField("response", "onApiResponse")
  m.tasks.Push(task)
  task.control = "RUN"
end sub

sub onApiResponse(event as Object)
  sourceNode = event.GetRoSGNode()
  for i = 0 to m.tasks.Count() - 1
    if m.tasks[i].id = sourceNode.id then
      m.tasks.Delete(i)
      exit for
    end if
  end for
  result = event.GetData()
  if result = invalid then return
  tag = result.tag
  if Left(tag, 8) = "account:" then
    onAccountResponse(result)
    return
  end if
  if Left(tag, 14) = "account-match:" then
    if not result.ok then
      m.status.text = result.error
      return
    end if
    for each candidate in result.data.items
      if candidate.kind = "track" then
        if m.queueIndex >= 0 and m.queueIndex < m.queue.Count() then m.queue[m.queueIndex] = candidate
        playItem(candidate)
        return
      end if
    end for
    m.status.text = "No se encontró esta canción en el catálogo."
    return
  end if
  if Left(tag, 13) = "directlyrics:" then
    if m.currentTrack = invalid then return
    trackId = Mid(tag, 14)
    if trackId <> m.currentTrack.id then return
    if result.ok then
      onPresentation("lyrics:" + trackId, result.data)
      if result.data.synced then return
    end if
    request("lyrics", "lyrics:" + trackId, "id", trackId)
    return
  end if
  if not result.ok then
    print "RMusic: "; tag; " error="; result.error
    if tag = "sync-load" then m.syncLoadPending = false
    if tag = "sync-save" then syncFromCloud()
    if Left(tag, 8) = "resolve:" then
      if m.currentTrack <> invalid and Mid(tag, 9) = m.currentTrack.id then
        m.status.text = "Preparando ruta compatible..."
        request("play", "play:" + m.currentTrack.id, "track", FormatJson(m.currentTrack))
      end if
      return
    end if
    if Left(tag, 7) = "lyrics:" then
      if m.currentTrack <> invalid then
        if Mid(tag, 8) = m.currentTrack.id then
          m.lyricMessage = "No se pudo obtener la letra de esta canción."
          m.lyricIndex = -2
          updateLyrics()
        end if
      end if
      return
    end if
    if Left(tag, 7) = "visual:" then return
    if tag = "health" and Left(m.base, 7) = "http://" then
      m.base = m.cloudBase
      registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
      registry.Write("service", m.base)
      registry.Flush()
      m.status.text = "El dispositivo local se desconectó. Usando respaldo..."
      request("health", "health", "", "")
    else if tag <> "warm" then
      m.status.text = result.error
    end if
    return
  end if
  data = result.data
  if tag = "sync-load" then
    m.syncLoadPending = false
    m.cloudRevision = data.revision
    if data.state <> invalid then m.cloudState = data.state
    if data.state <> invalid and data.state.rokuFavorites <> invalid then
      m.favorites = data.state.rokuFavorites
      registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
      registry.Write("favorites", FormatJson(m.favorites))
      registry.Flush()
      renderBrowse()
      renderFull()
    end if
    if data.state <> invalid and data.state.playback <> invalid then applyRemotePlayback(data.state.playback)
    return
  else if tag = "sync-save" then
    m.cloudRevision = data.revision
    if data.state <> invalid then m.cloudState = data.state
    return
  end if
  if Left(tag, 14) = "sync-playback:" then
    if m.pendingRemotePlayback = invalid then return
    eventId = Mid(tag, 15)
    if eventId <> m.pendingRemotePlayback.eventId then return
    chosen = invalid
    for each candidate in data.items
      if candidate.kind = "track" then
        chosen = candidate
        exit for
      end if
    end for
    if chosen = invalid then return
    m.queue = [chosen]
    m.queueIndex = 0
    m.suppressPlaybackPublish = true
    m.pendingRemotePlaying = m.pendingRemotePlayback.playing
    m.pendingRemotePosition = m.pendingRemotePlayback.positionMs
    m.pendingRemotePlayback = invalid
    playItem(chosen)
    return
  end if
  if Left(tag, 7) = "lyrics:" or Left(tag, 7) = "visual:" then
    onPresentation(tag, data)
    return
  end if
  if tag = "health" then
    m.status.text = "Conectado. Usa las flechas y OK."
    syncFromCloud()
    m.syncTimer.control = "start"
    request("home", "home", "", "")
  else if tag = "home" then
    rows = []
    for each section in data.sections
      if section.items.Count() > 0 then rows.Push({ title: section.title, items: section.items })
    end for
    m.homeRows = rows
    if m.mode = "home" then showRows(homeWithRecent())
    print "RMusic: Inicio cargado, secciones="; rows.Count()
  else if tag = "search" then
    if m.mode <> "search" then return
    m.searchItems = data.items
    showSearchResults()
  else if tag = "detail" then
    if m.mode <> "detail" then return
    m.detailTracks = data.items
    renderDetail()
  else if Left(tag, 8) = "resolve:" or Left(tag, 5) = "play:" then
    if m.currentTrack = invalid then return
    expectedId = Mid(tag, 6)
    if Left(tag, 8) = "resolve:" then expectedId = Mid(tag, 9)
    if expectedId <> m.currentTrack.id then return
    if data.mime = "audio/webm" or data.mime = "audio/ogg" then
      m.status.text = "Formato de audio no compatible con Roku."
      return
    end if
    content = CreateObject("roSGNode", "ContentNode")
    content.url = data.url
    content.title = data.title
    if data.http_headers <> invalid and data.http_headers.Count() > 0 then content.HttpHeaders = data.http_headers
    if data.mime = "audio/mpeg" or data.mime = "audio/mp3" then
      content.streamFormat = "mp3"
    else
      content.streamFormat = "mp4"
    end if
    m.audio.control = "stop"
    m.audio.content = content
    m.currentStreamDirect = false
    if data.direct <> invalid and data.direct then m.currentStreamDirect = true
    m.presentationTrackReady = true
    m.audio.control = "play"
  end if
end sub

function homeWithRecent() as Object
  rows = []
  if m.recent.Count() > 0 then rows.Push({ title: "Escuchados recientemente", items: m.recent })
  for each kind in ["track","playlist","album","artist"]
    for each section in m.homeRows
      if section.items.Count() > 0 then
        if section.items[0].kind = kind then rows.Push(section)
      end if
    end for
  end for
  return rows
end function

sub onWarmTimer()
  if m.warmTrack <> invalid then request("warm", "warm", "track", FormatJson(m.warmTrack))
end sub

function formatTime(value as Integer) as String
  if value < 0 then value = 0
  minutes = Int(value / 60)
  seconds = value - minutes * 60
  suffix = Str(seconds).Trim()
  if seconds < 10 then suffix = "0" + suffix
  return Str(minutes).Trim() + ":" + suffix
end function

sub onAudioPosition()
  if m.currentTrack = invalid then return
  if m.focusZone = "lyrics" or m.focusZone = "player" then updateLyrics()
  position = m.audio.position
  if position = invalid then return
  duration = m.audio.duration
  if duration = invalid or duration <= 0 then duration = m.currentTrack.duration_ms / 1000
  if duration <= 0 then return
  fraction = position / duration
  if fraction < 0 then fraction = 0
  if fraction > 1 then fraction = 1
  m.miniProgress.width = Int(1760 * fraction)
  m.fullProgress.width = Int(851 * fraction)
  m.fullPosition.text = formatTime(Int(position))
  m.fullDuration.text = formatTime(Int(duration))
end sub

sub playItem(item as Object)
  if item = invalid then return
  if item.accountMatch = true then
    request("search", "account-match:" + item.id, "q", item.title + " " + item.artist)
    return
  end if
  m.currentTrack = item
  m.playingTitle.text = item.title
  m.playingArtist.text = item.artist
  m.playingArt.uri = item.art
  m.status.text = "Preparando audio..."
  m.fullTitle.text = item.title
  m.fullArtist.text = item.artist
  m.fullArt.uri = item.art
  loadPresentation(item)
  m.miniProgress.width = 1
  m.fullProgress.width = 1
  m.fullPosition.text = "0:00"
  m.fullDuration.text = formatTime(Int(item.duration_ms / 1000))
  m.currentStreamDirect = false
  m.directFallbackUsed = false
  m.directFallbackSeek = 0
  addRecent(item)
  renderMini()
  renderFull()
  request("resolve", "resolve:" + item.id, "track", FormatJson(item))
  if m.queueIndex + 1 < m.queue.Count() then request("warm", "warm", "track", FormatJson(m.queue[m.queueIndex + 1]))
end sub

sub addRecent(item as Object)
  updated = [item]
  for each old in m.recent
    if old.id <> item.id and updated.Count() < 20 then updated.Push(old)
  end for
  m.recent = updated
end sub

sub onAudioState()
  state = m.audio.state
  if state = "playing" then
    m.status.text = "Reproduciendo"
    m.status.visible = false
    if m.directFallbackSeek > 0 then
      m.audio.seek = m.directFallbackSeek
      m.directFallbackSeek = 0
    else if m.pendingRemotePosition > 0 then
      m.audio.seek = m.pendingRemotePosition / 1000
      m.pendingRemotePosition = 0
    end if
    if m.pendingRemotePlaying = false then
      m.pendingRemotePlaying = invalid
      m.audio.control = "pause"
    else if m.suppressPlaybackPublish then
      m.pendingRemotePlaying = invalid
      m.suppressPlaybackPublish = false
    else
      publishPlayback(true)
    end if
  else if state = "buffering" then
    m.status.text = "Cargando audio..."
  else if state = "paused" then
    if m.suppressPlaybackPublish then
      m.suppressPlaybackPublish = false
    else
      publishPlayback(false)
    end if
  else if state = "error" then
    if m.currentStreamDirect and not m.directFallbackUsed and m.currentTrack <> invalid then
      m.directFallbackUsed = true
      m.currentStreamDirect = false
      if m.audio.position <> invalid then m.directFallbackSeek = m.audio.position
      m.status.text = "Cambiando a la ruta compatible..."
      m.status.visible = true
      request("play", "play:" + m.currentTrack.id, "track", FormatJson(m.currentTrack))
      return
    end if
    m.status.text = "No se pudo reproducir: " + m.audio.errorMsg
    m.status.visible = true
  else if state = "finished" then
    if m.repeatMode = 2 and m.currentTrack <> invalid then
      playItem(m.currentTrack)
    else
      nextTrack()
    end if
  end if
  renderMini()
end sub

sub publishPlayback(playing as Boolean)
  if m.currentTrack = invalid or m.cloudRevision = invalid then return
  now = CreateObject("roDateTime").AsSeconds()
  eventId = m.deviceId + "-" + Str(now).Trim() + "-" + Str(Int(Rnd(0) * 1000000)).Trim()
  positionMs = 0
  if m.audio.position <> invalid then positionMs = Int(m.audio.position * 1000)
  m.cloudState.playback = {
    eventId: eventId,
    origin: m.deviceId,
    updatedAt: now * 1000,
    playing: playing,
    positionMs: positionMs,
    track: m.currentTrack
  }
  m.lastPlaybackEvent = eventId
  syncToCloud()
end sub

sub applyRemotePlayback(playback as Object)
  if playback.eventId = invalid or playback.track = invalid then return
  if playback.eventId = m.lastPlaybackEvent or playback.origin = m.deviceId then return
  m.lastPlaybackEvent = playback.eventId
  target = playback.track
  targetTitle = target.title
  if targetTitle = invalid or targetTitle = "" then targetTitle = target.name
  targetArtist = target.artist
  if targetArtist = invalid or targetArtist = "" then targetArtist = target.artists
  if targetTitle = invalid or targetTitle = "" then return
  if targetArtist = invalid then targetArtist = ""
  if m.currentTrack <> invalid then
    sameTitle = LCase(m.currentTrack.title.Trim()) = LCase(targetTitle.Trim())
    sameArtist = LCase(m.currentTrack.artist.Trim()) = LCase(targetArtist.Trim())
    if sameTitle and sameArtist then
      m.suppressPlaybackPublish = true
      if playback.positionMs <> invalid and Abs(Int(m.audio.position * 1000) - playback.positionMs) > 5000 then m.audio.seek = playback.positionMs / 1000
      if playback.playing and m.audio.state = "paused" then
        m.audio.control = "resume"
      else if not playback.playing and m.audio.state = "playing" then
        m.audio.control = "pause"
      else
        m.suppressPlaybackPublish = false
      end if
      return
    end if
  end if
  m.pendingRemotePlayback = playback
  query = targetTitle
  if targetArtist <> "" then query = query + " " + targetArtist
  request("search", "sync-playback:" + playback.eventId, "q", query)
end sub

sub togglePause()
  if m.audio.state = "playing" then
    m.audio.control = "pause"
  else if m.audio.state = "paused" then
    m.audio.control = "resume"
  end if
  renderMini()
end sub

sub nextTrack()
  if m.queue.Count() = 0 then return
  if m.shuffle and m.queue.Count() > 1 then
    m.queueIndex = (m.queueIndex + 1 + Int(Rnd(0) * (m.queue.Count() - 1))) mod m.queue.Count()
  else if m.queueIndex + 1 < m.queue.Count() then
    m.queueIndex = m.queueIndex + 1
  else if m.repeatMode = 1 then
    m.queueIndex = 0
  else
    m.status.text = "Cola terminada"
    return
  end if
  playItem(m.queue[m.queueIndex])
end sub

sub previousTrack()
  if m.queueIndex <= 0 then return
  m.queueIndex = m.queueIndex - 1
  playItem(m.queue[m.queueIndex])
end sub

function isFavorite(id as String) as Boolean
  for each item in m.favorites
    if item.id = id then return true
  end for
  return false
end function

sub toggleFavorite(item as Object)
  if item = invalid then return
  updated = []
  found = false
  for each old in m.favorites
    if old.id = item.id then
      found = true
    else
      updated.Push(old)
    end if
  end for
  if not found then updated.Push(item)
  m.favorites = updated
  registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
  registry.Write("favorites", FormatJson(m.favorites))
  registry.Flush()
  syncToCloud()
  if m.mode = "detail" then renderDetail()
  renderFull()
end sub
