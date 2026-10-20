sub initPresentation()
  ids = ["homeBackdrop", "homeArtTimer", "homeFade", "headerGlass", "headerArt", "headerTitle", "headerArtist", "appBackdrop", "fullLyrics", "fullVerse", "inlineVerseFade", "fullHint", "fullActionFocus", "fullFocusAnimation", "fullFocusMove", "actionFocusAnimation", "actionFocusMove", "lyricsScreen", "lyricsBackdrop", "lyricsArt", "lyricsTitle", "lyricsArtist", "lyricsPrevious", "lyricsCurrent", "lyricsNext", "lyricsProgress", "lyricsTime", "lyricsHint", "heroArt", "heroAnimation", "heroMove", "heroScale", "heroTimer", "playerFade", "lyricsFade", "verseFade"]
  for each id in ids
    m[id] = m.top.FindNode(id)
  end for
  m.playerReturnZone = "mini"
  m.playerHeroOrigin = [75,964]
  m.playerHeroScale = [1,1]
  m.heroTimer.ObserveField("fire", "finishHero")
  m.homeArtTimer.ObserveField("fire", "updateHomeArtwork")
  m.homeBackdrop.ObserveField("loadStatus", "onHomeArtworkLoaded")
  m.lyricCache = {}
  m.lyricCacheOrder = []
  m.lyricLines = []
  m.lyricOffset = 0.0
  m.lyricIndex = -2
  m.lyricMessage = "Buscando letra sincronizada..."
  m.presentationTrackReady = false
  m.dynamicBackdrop = ""
  m.accent = "0x6d8dffff"
end sub

sub updateHomeArtwork()
  if m.pendingHomeArt <> invalid then m.homeBackdrop.uri = m.pendingHomeArt
end sub

sub onHomeArtworkLoaded()
  if m.homeBackdrop.loadStatus = "ready" then
    m.homeFade.control = "stop"
    m.homeFade.control = "start"
  end if
end sub

sub loadPresentation(item as Object)
  m.presentationTrackReady = false
  m.lyricLines = []
  m.lyricOffset = 0.0
  m.lyricIndex = -2
  m.lyricMessage = "Buscando letra sincronizada..."
  m.dynamicBackdrop = ""
  m.fullBackdrop.uri = ""
  m.lyricsBackdrop.uri = ""
  m.accent = "0x6d8dffff"
  m.lyricsHint.text = "OK: pausa    Izq/Der: sincronizar    Atrás: reproductor"
  m.lyricsProgress.width = 1
  m.lyricsArt.uri = item.art
  m.lyricsTitle.text = item.title
  m.lyricsArtist.text = item.artist
  requestDirectLyrics(item)
  request("visual", "visual:" + item.id, "id", item.id)
  updateLyrics()
end sub

sub onPresentation(tag as String, data as Object)
  if m.currentTrack = invalid then return
  if Left(tag, 7) = "lyrics:" then
    if Mid(tag, 8) <> m.currentTrack.id then return
    m.lyricLines = data.lines
    print "RMusic: letra recibida, versos="; m.lyricLines.Count()
    if data.synced then
      if not m.lyricCache.DoesExist(m.currentTrack.id) then m.lyricCacheOrder.Push(m.currentTrack.id)
      m.lyricCache[m.currentTrack.id] = data
      if m.lyricCacheOrder.Count() > 12 then m.lyricCache.Delete(m.lyricCacheOrder.Shift())
    end if
    m.lyricIndex = -2
    m.lyricMessage = "No hay letra sincronizada disponible para esta canción."
    if data.plain <> invalid and data.plain <> "" then m.lyricMessage = "Esta canción tiene letra sin tiempos. No se puede seguir automáticamente."
    updateLyrics()
  else if Left(tag, 7) = "visual:" then
    if Mid(tag, 8) <> m.currentTrack.id then return
    m.dynamicBackdrop = data.url
    m.accent = data.accent
    m.fullBackdrop.uri = data.url
    m.appBackdrop.uri = data.url
    m.lyricsBackdrop.uri = data.url
    m.fullProgress.color = m.accent
    m.lyricsProgress.color = m.accent
    m.miniProgress.color = m.accent
  end if
end sub

sub openLyrics()
  if m.currentTrack = invalid then return
  m.heroAnimation.control = "stop"
  m.heroTimer.control = "stop"
  finishHero()
  m.audio.notificationInterval = 0.25
  print "RMusic: abrir letra, versos="; m.lyricLines.Count()
  m.focusZone = "lyrics"
  m.fullPlayer.visible = false
  m.lyricsScreen.visible = true
  m.lyricsScreen.opacity = 0
  m.lyricsFade.control = "start"
  m.lyricIndex = -2
  updateLyrics()
end sub

sub updateLyrics()
  position = m.audio.position
  if position = invalid then position = 0
  if not m.presentationTrackReady then position = 0
  target = position + m.lyricOffset
  index = -1
  low = 0
  high = m.lyricLines.Count() - 1
  while low <= high
    middle = Int((low + high) / 2)
    if m.lyricLines[middle].time <= target then
      index = middle
      low = middle + 1
    else
      high = middle - 1
    end if
  end while
  if index <> m.lyricIndex then
    m.lyricIndex = index
    m.lyricsPrevious.text = ""
    m.lyricsNext.text = ""
    if m.lyricLines.Count() = 0 then
      m.lyricsCurrent.text = m.lyricMessage
    else if index < 0 then
      m.lyricsCurrent.text = "La letra comienza en unos segundos"
      m.lyricsNext.text = m.lyricLines[0].text
    else
      verse = m.lyricLines[index].text
      if verse = "" then verse = "Música"
      m.lyricsCurrent.text = verse
      if index > 0 then m.lyricsPrevious.text = m.lyricLines[index - 1].text
      if index + 1 < m.lyricLines.Count() then m.lyricsNext.text = m.lyricLines[index + 1].text
    end if
    m.fullVerse.text = ""
    if m.lyricLines.Count() > 0 then
      if index >= 0 then m.fullVerse.text = m.lyricsCurrent.text
    end if
    if m.focusZone = "player" then
      m.inlineVerseFade.control = "stop"
      m.inlineVerseFade.control = "start"
    end if
    if m.focusZone = "lyrics" then
      m.verseFade.control = "stop"
      m.verseFade.control = "start"
    end if
  end if
  m.lyricsTime.text = formatTime(Int(position))
  duration = m.audio.duration
  if duration <> invalid and duration > 0 then m.lyricsProgress.width = Int(1420 * position / duration)
end sub

sub animateHero(opening as Boolean)
  if m.currentTrack = invalid then return
  m.heroAnimation.control = "stop"
  m.heroTimer.control = "stop"
  m.heroArt.uri = m.currentTrack.art
  m.heroArt.visible = true
  if opening then
    m.heroMove.keyValue = [m.playerHeroOrigin, [175, 178]]
    m.heroScale.keyValue = [m.playerHeroScale, [6.5104, 6.5104]]
    m.fullArt.opacity = 0
    m.fullPlayer.opacity = 0
    m.playerFade.control = "stop"
    m.playerFade.control = "start"
  else
    m.heroMove.keyValue = [[175, 178], m.playerHeroOrigin]
    m.heroScale.keyValue = [[6.5104, 6.5104], m.playerHeroScale]
  end if
  m.heroAnimation.control = "start"
  m.heroTimer.control = "start"
end sub

sub finishHero()
  m.heroArt.visible = false
  m.fullArt.opacity = 1
end sub


sub requestDirectLyrics(item as Object)
  if m.lyricCache.DoesExist(item.id) then
    onPresentation("lyrics:" + item.id, m.lyricCache[item.id])
    return
  end if
  task = CreateObject("roSGNode", "LyricsTask")
  m.requestNumber = m.requestNumber + 1
  task.id = "lyrics_" + m.requestNumber.ToStr()
  task.trackTitle = item.title
  task.artist = item.artist
  task.duration = item.duration_ms / 1000.0
  task.tag = "directlyrics:" + item.id
  task.ObserveField("response", "onApiResponse")
  m.tasks.Push(task)
  task.control = "RUN"
end sub
