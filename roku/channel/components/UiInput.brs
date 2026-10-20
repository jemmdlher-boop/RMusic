sub goHome()
  m.mode = "home"
  m.selectedNav = 0
  m.focusZone = "cards"
  renderBrowse()
  if m.homeRows.Count() > 0 then
    showRows(homeWithRecent())
  else
    m.status.text = "Cargando recomendaciones..."
    request("home", "home", "", "")
  end if
end sub

sub showSearchResults()
  groups = [
    { title: "Mejor resultado", kind: "best", items: [] },
    { title: "Canciones", kind: "track", items: [] },
    { title: "Artistas", kind: "artist", items: [] },
    { title: "Álbumes", kind: "album", items: [] },
    { title: "Playlists", kind: "playlist", items: [] }
  ]
  if m.searchItems.Count() > 0 then groups[0].items.Push(m.searchItems[0])
  for each item in m.searchItems
    for i = 1 to 4
      if groups[i].kind = item.kind then groups[i].items.Push(item)
    end for
  end for
  rows = []
  for each group in groups
    if group.items.Count() > 0 then rows.Push({ title: group.title, items: group.items })
  end for
  m.focusZone = "cards"
  showRows(rows)
  refreshCardFocus()
  renderBrowse()
end sub

sub openNav()
  if m.navIndex = 6 then
    if m.currentTrack <> invalid then
      openPlayer()
    else
      m.status.text = "Primero elige una canción."
    end if
    return
  end if
  m.selectedNav = m.navIndex
  if m.navIndex = 0 then
    goHome()
  else if m.navIndex = 1 then
    m.mode = "search"
    m.focusZone = "search"
    m.rows = []
    renderBrowse()
    renderRows()
  else if m.navIndex = 7 then
    openAccount()
  else
    rows = []
    if m.navIndex = 2 then
      m.mode = "library"
      if m.accountPlaylists.Count() > 0 then rows.Push({ title: "Playlists de tu cuenta", items: m.accountPlaylists })
      if m.favorites.Count() > 0 then rows.Push({ title: "Tus favoritos", items: m.favorites })
      if m.recent.Count() > 0 then rows.Push({ title: "Escuchados recientemente", items: m.recent })
    else
      m.mode = "category"
      if m.navIndex = 3 and m.accountPlaylists.Count() > 0 then rows.Push({ title: "Tus playlists", items: m.accountPlaylists })
      kind = "playlist"
      if m.navIndex = 4 then kind = "album"
      if m.navIndex = 5 then kind = "artist"
      items = []
      for each section in m.homeRows
        for each item in section.items
          if item.kind = kind then items.Push(item)
        end for
      end for
      if items.Count() > 0 then rows.Push({ title: m.navNames[m.navIndex], items: items })
    end if
    m.focusZone = "cards"
    renderBrowse()
    showRows(rows)
  end if
  renderNav()
end sub

sub openDetail(item as Object)
  m.returnMode = m.mode
  m.returnRows = m.rows
  m.returnSelectedNav = m.selectedNav
  m.mode = "detail"
  m.detail = item
  m.detailTracks = []
  m.detailActionIndex = 0
  m.trackIndex = 0
  m.trackTop = 0
  m.focusZone = "detailActions"
  renderBrowse()
  if item.accountTracks <> invalid then
    m.detailTracks = item.accountTracks
    renderDetail()
    return
  end if
  request("detail", "detail", "id", item.id)
end sub

sub selectCard()
  if m.rowIndex >= m.rows.Count() then return
  row = m.rows[m.rowIndex]
  if m.colIndex >= row.items.Count() then return
  item = row.items[m.colIndex]
  if item.kind = "track" then
    m.queue = []
    for each candidate in row.items
      if candidate.kind = "track" then m.queue.Push(candidate)
    end for
    m.queueIndex = 0
    for i = 0 to m.queue.Count() - 1
      if m.queue[i].id = item.id then m.queueIndex = i
    end for
    playItem(item)
  else
    openDetail(item)
  end if
end sub

sub playDetail(shuffled as Boolean)
  if m.detailTracks.Count() = 0 then
    m.status.text = "Esta colección no tiene canciones disponibles."
    return
  end if
  m.shuffle = shuffled
  m.queue = m.detailTracks
  m.queueIndex = 0
  if shuffled and m.queue.Count() > 1 then m.queueIndex = Int(Rnd(0) * m.queue.Count())
  playItem(m.queue[m.queueIndex])
end sub

sub openPlayer()
  if m.currentTrack = invalid then return
  m.playerReturnZone = m.focusZone
  m.playerHeroOrigin = [75,964]
  m.playerHeroScale = [1,1]
  if m.focusZone = "header" then
    m.playerHeroOrigin = [74,58]
    m.playerHeroScale = [0.833333,0.833333]
  end if
  m.focusZone = "player"
  m.audio.notificationInterval = 0.25
  m.lyricIndex = -2
  updateLyrics()
  m.fullIndex = 1
  renderFull()
  renderNav()
  animateHero(true)
end sub

sub openKeyboard(purpose as String)
  m.keyboardReturnZone = m.focusZone
  m.keyboardPurpose = purpose
  m.keyboardIndex = 0
  if purpose = "service" then
    m.keyboardTitle.text = "Dirección de RMusic Cloud"
    m.keyboardValue = m.base
    if m.keyboardValue = "" then m.keyboardValue = "http://"
  else
    m.keyboardTitle.text = "Buscar música"
    m.keyboardValue = m.query
  end if
  m.focusZone = "keyboard"
  renderKeyboard()
  renderNav()
end sub

sub submitKeyboard()
  value = m.keyboardValue.Trim()
  purpose = m.keyboardPurpose
  m.focusZone = m.keyboardReturnZone
  m.keyboardOverlay.visible = false
  if purpose = "service" then
    if Left(value, 8) <> "https://" and Left(value, 7) <> "http://" then
      m.status.text = "La dirección debe comenzar con http:// o https://"
      renderNav()
      return
    end if
    while Right(value, 1) = "/"
      value = Left(value, Len(value) - 1)
    end while
    m.base = value
    registry = CreateObject("roRegistrySection", "RMusicRokuNuevo")
    registry.Write("service", m.base)
    registry.Flush()
    m.status.text = "Comprobando servicio..."
    request("health", "health", "", "")
  else if value <> "" then
    m.query = value
    m.mode = "search"
    m.selectedNav = 1
    m.focusZone = "search"
    renderBrowse()
    m.status.text = "Buscando " + value + "..."
    request("search", "search", "q", value)
  end if
  renderNav()
end sub

sub moveKeyboard(key as String)
  index = m.keyboardIndex
  row = Int(index / 10)
  col = index - row * 10
  if index >= 40 then
    row = 4
    col = index - 40
  end if
  if key = "left" then
    if col > 0 then index = index - 1
  else if key = "right" then
    if row < 4 and col < 9 then index = index + 1
    if row = 4 and col < 2 then index = index + 1
  else if key = "up" then
    if row = 4 then
      index = 32 + col * 2
    else if row > 0 then
      index = index - 10
    end if
  else if key = "down" then
    if row = 3 then
      index = 40 + Int(col / 4)
      if index > 42 then index = 42
    else if row < 3 then
      index = index + 10
    end if
  end if
  m.keyboardIndex = index
  renderKeyboard()
end sub

sub moveCard(key as String)
  row = m.rowIndex
  col = m.colIndex
  if key = "left" then
    if col = 0 then
      m.focusZone = "nav"
      renderNav()
      renderRows()
      return
    end if
    col = col - 1
  else if key = "right" then
    if col + 1 < m.rows[row].items.Count() then col = col + 1
  else if key = "up" then
    if row > 0 then
      row = row - 1
    else if m.mode = "search" then
      m.focusZone = "search"
      renderBrowse()
      renderRows()
      return
    else
      if m.mode = "home" then m.focusZone = "header" else m.focusZone = "nav"
      renderNav()
      renderRows()
      return
    end if
  else if key = "down" then
    if row + 1 < m.rows.Count() then
      row = row + 1
    else
      m.lastContentZone = "cards"
      m.focusZone = "mini"
      renderMini()
      refreshCardFocus()
      return
    end if
  end if
  if row <> m.rowIndex then
    if col >= m.rows[row].items.Count() then col = m.rows[row].items.Count() - 1
  end if
  m.rowIndex = row
  m.colIndex = col
  needsRender = false
  if row < m.rowTop then
    m.rowTop = row
    needsRender = true
  else if row >= m.rowTop + rowCapacity() then
    m.rowTop = row - rowCapacity() + 1
    needsRender = true
  end if
  offset = m.rowOffsets[row]
  visibleCount = cardCapacity()
  if col < offset then
    m.rowOffsets[row] = col
    needsRender = true
  else if col >= offset + visibleCount then
    m.rowOffsets[row] = col - visibleCount + 1
    needsRender = true
  end if
  if needsRender then
    renderRows()
  else
    refreshCardFocus()
  end if
end sub

sub chooseMini()
  if m.miniIndex = 0 then
    previousTrack()
  else if m.miniIndex = 1 then
    togglePause()
  else if m.miniIndex = 2 then
    nextTrack()
  else if m.miniIndex = 3 then
    openPlayer()
  else
    if m.currentTrack <> invalid then
      m.focusZone = "queue"
      m.queueCursor = m.queueIndex
      renderFull()
    end if
  end if
end sub

sub chooseFull()
  if m.fullIndex = 0 then
    previousTrack()
  else if m.fullIndex = 1 then
    togglePause()
  else if m.fullIndex = 2 then
    nextTrack()
  else if m.fullIndex = 3 then
    m.shuffle = not m.shuffle
  else if m.fullIndex = 4 then
    m.repeatMode = m.repeatMode + 1
    if m.repeatMode > 2 then m.repeatMode = 0
  else if m.fullIndex = 5 then
    toggleFavorite(m.currentTrack)
  else if m.fullIndex = 6 then
    m.focusZone = "queue"
    m.queueCursor = m.queueIndex
  else if m.fullIndex = 7 then
    openLyrics()
    return
  end if
  renderFull()
end sub

function onKeyEvent(key as String, pressed as Boolean) as Boolean
  if m.focusZone = "account" then
    if not pressed then return true
    return accountKey(key)
  end if
  if not pressed then return false
  if m.focusZone = "lyrics" then
    if key = "back" or key = "options" then
      m.audio.notificationInterval = 0.25
      m.lyricsScreen.visible = false
      m.focusZone = "player"
      renderFull()
    else if key = "OK" or key = "play" or key = "playpause" then
      togglePause()
    else if key = "left" or key = "right" then
      if key = "left" then m.lyricOffset = m.lyricOffset - 0.5 else m.lyricOffset = m.lyricOffset + 0.5
      m.lyricsHint.text = "Ajuste: " + m.lyricOffset.ToStr() + " s   OK: pausa   Atrás: reproductor"
      updateLyrics()
    else if key = "fwd" then
      nextTrack()
    else if key = "rev" then
      previousTrack()
    end if
    return true
  end if
  if key = "options" and m.focusZone <> "keyboard" and m.currentTrack <> invalid then
    if m.focusZone = "player" then openLyrics() else openPlayer()
    return true
  end if
  if key = "play" or key = "playpause" then
    togglePause()
    return true
  else if key = "fwd" then
    nextTrack()
    return true
  else if key = "rev" then
    previousTrack()
    return true
  end if

  if m.focusZone = "keyboard" then
    if key = "back" then
      m.focusZone = m.keyboardReturnZone
      m.keyboardOverlay.visible = false
      renderNav()
      return true
    else if key = "OK" then
      if m.keyboardIndex = 42 then
        submitKeyboard()
      else if m.keyboardIndex = 41 then
        if Len(m.keyboardValue) > 0 then m.keyboardValue = Left(m.keyboardValue, Len(m.keyboardValue) - 1)
        renderKeyboard()
      else
        if Len(m.keyboardValue) < 160 then m.keyboardValue = m.keyboardValue + m.keyChars[m.keyboardIndex]
        renderKeyboard()
      end if
      return true
    else if key = "left" or key = "right" or key = "up" or key = "down" then
      moveKeyboard(key)
      return true
    end if
    return true
  end if

  if m.focusZone = "queue" then
    if key = "back" or key = "left" then
      m.focusZone = "player"
      renderFull()
    else if key = "up" and m.queueCursor > 0 then
      m.queueCursor = m.queueCursor - 1
      renderQueue()
    else if key = "down" and m.queueCursor + 1 < m.queue.Count() then
      m.queueCursor = m.queueCursor + 1
      renderQueue()
    else if key = "OK" and m.queueCursor < m.queue.Count() then
      m.queueIndex = m.queueCursor
      playItem(m.queue[m.queueIndex])
      m.focusZone = "player"
      renderFull()
    end if
    return true
  end if

  if m.focusZone = "player" then
    if key = "back" then
      m.audio.notificationInterval = 1
      animateHero(false)
      m.focusZone = m.playerReturnZone
      if m.focusZone = invalid then m.focusZone = "mini"
      m.fullPlayer.visible = false
      renderBrowse()
      refreshCardFocus()
      renderMini()
      renderNav()
    else if key = "left" or key = "right" then
      if m.fullIndex = 8 then
        if m.audio.duration <> invalid and m.audio.duration > 0 and m.audio.position <> invalid then
          delta = 10
          if key = "left" then delta = -10
          target = m.audio.position + delta
          if target < 0 then target = 0
          if target > m.audio.duration - 1 then target = m.audio.duration - 1
          m.audio.seek = target
        end if
      else
        first = 0
        last = 2
        if m.fullIndex >= 3 then
          first = 3
          last = 7
        end if
        if key = "left" and m.fullIndex > first then m.fullIndex = m.fullIndex - 1
        if key = "right" and m.fullIndex < last then m.fullIndex = m.fullIndex + 1
        renderFull()
      end if
    else if key = "up" then
      if m.fullIndex >= 3 and m.fullIndex <= 7 then m.fullIndex = 1 else m.fullIndex = 8
      renderFull()
    else if key = "down" then
      if m.fullIndex = 8 then
        m.fullIndex = 1
      else if m.fullIndex < 3 then
        m.fullIndex = 7
      end if
      renderFull()
    else if key = "OK" then
      chooseFull()
    end if
    return true
  end if

  if key = "back" then
    if m.mode = "detail" then
      m.mode = m.returnMode
      m.selectedNav = m.returnSelectedNav
      m.focusZone = "cards"
      renderBrowse()
      showRows(m.returnRows)
    else if m.mode <> "home" then
      goHome()
    else
      m.focusZone = "nav"
      renderNav()
    end if
    return true
  end if

  if m.focusZone = "header" then
    if key = "OK" then openPlayer()
    if key = "right" then
      m.focusZone = "nav"
      m.navIndex = 0
    else if key = "down" then
      if m.mode = "search" then
        m.focusZone = "search"
      else if m.mode = "detail" then
        m.focusZone = "detailActions"
      else
        m.focusZone = "cards"
      end if
      renderBrowse()
      refreshCardFocus()
    end if
    renderNav()
    return true
  end if

  if m.focusZone = "nav" then
    position = 0
    for i = 0 to m.navOrder.Count() - 1
      if m.navOrder[i] = m.navIndex then position = i
    end for
    if key = "left" then
      if position > 0 then
        m.navIndex = m.navOrder[position - 1]
      else
        m.focusZone = "header"
      end if
    end if
    if key = "right" and position + 1 < m.navOrder.Count() then m.navIndex = m.navOrder[position + 1]
    if key = "OK" then openNav()
    if key = "down" then
      if m.mode = "search" then
        m.focusZone = "search"
      else if m.mode = "detail" then
        m.focusZone = "detailActions"
      else
        m.focusZone = "cards"
      end if
      renderBrowse()
      renderRows()
    end if
    renderNav()
    return true
  end if

  if m.focusZone = "search" then
    if key = "OK" then openKeyboard("search")
    if key = "left" then
      m.focusZone = "nav"
      renderBrowse()
    end if
    if key = "down" and m.rows.Count() > 0 then
      m.focusZone = "cards"
      renderBrowse()
      refreshCardFocus()
    end if
    return true
  end if

  if m.focusZone = "cards" then
    if key = "OK" then selectCard()
    if key = "options" then openKeyboard("search")
    if key = "left" or key = "right" or key = "up" or key = "down" then
      if m.rows.Count() > 0 then
        moveCard(key)
      else if key = "left" then
        m.focusZone = "nav"
        renderNav()
      else if key = "down" then
        m.focusZone = "mini"
        renderMini()
      end if
    end if
    return true
  end if

  if m.focusZone = "detailActions" then
    if key = "left" and m.detailActionIndex > 0 then m.detailActionIndex = m.detailActionIndex - 1
    if key = "right" and m.detailActionIndex < 2 then m.detailActionIndex = m.detailActionIndex + 1
    if key = "down" and m.detailTracks.Count() > 0 then m.focusZone = "tracks"
    if key = "up" then m.focusZone = "nav"
    if key = "OK" then
      if m.detailActionIndex = 0 then playDetail(false)
      if m.detailActionIndex = 1 then playDetail(true)
      if m.detailActionIndex = 2 then toggleFavorite(m.detail)
    end if
    renderDetail()
    renderNav()
    return true
  end if

  if m.focusZone = "tracks" then
    if key = "up" then
      if m.trackIndex = 0 then
        m.focusZone = "detailActions"
      else
        m.trackIndex = m.trackIndex - 1
      end if
    else if key = "down" then
      if m.trackIndex + 1 < m.detailTracks.Count() then
        m.trackIndex = m.trackIndex + 1
      else
        m.focusZone = "mini"
        renderMini()
      end if
    else if key = "left" then
      m.focusZone = "nav"
      renderNav()
    else if key = "OK" then
      m.queue = m.detailTracks
      m.queueIndex = m.trackIndex
      playItem(m.detailTracks[m.trackIndex])
    end if
    if m.trackIndex < m.trackTop then m.trackTop = m.trackIndex
    if m.trackIndex >= m.trackTop + 5 then m.trackTop = m.trackIndex - 4
    renderDetail()
    return true
  end if

  if m.focusZone = "mini" then
    if key = "left" and m.miniIndex > 0 then m.miniIndex = m.miniIndex - 1
    if key = "right" and m.miniIndex < 4 then m.miniIndex = m.miniIndex + 1
    if key = "up" then
      m.focusZone = m.lastContentZone
      if m.mode = "detail" then renderDetail() else refreshCardFocus()
      renderNav()
    end if
    if key = "OK" then chooseMini()
    renderMini()
    return true
  end if
  return false
end function
