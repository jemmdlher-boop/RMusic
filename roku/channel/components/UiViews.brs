sub renderBrowse()
  m.searchField.visible = m.mode = "search"
  m.detailLayer.visible = m.mode = "detail"
  m.rowsLayer.visible = m.mode <> "detail"
  m.feature.visible = m.mode = "home"
  m.homeBackdrop.visible = m.mode = "home"
  m.heading.visible = m.mode <> "home" and m.mode <> "detail"
  m.subtitle.visible = m.mode <> "home" and m.mode <> "detail"
  if m.mode = "home" then
    m.rowsLayer.translation = [0,590]
    m.status.translation = [4,716]
    m.status.width = 850
  else if m.mode = "search" then
    m.rowsLayer.translation = [0,420]
    m.status.translation = [4,906]
    m.status.width = 1750
  else
    m.rowsLayer.translation = [0,300]
    m.status.translation = [4,906]
    m.status.width = 1750
  end if
  m.status.visible = m.mode <> "detail" and m.status.text <> "Reproduciendo" and Left(m.status.text,9) <> "Conectado"
  if m.mode = "home" then
    m.heading.text = "Buenas tardes"
    m.subtitle.text = "¿Qué quieres escuchar?"
  else if m.mode = "search" then
    m.heading.text = "Buscar música"
    m.subtitle.text = "Canciones, artistas, álbumes y playlists"
    if m.query = "" then
      m.searchText.text = "Selecciona aquí para escribir"
    else
      m.searchText.text = m.query
    end if
    if m.focusZone = "search" then
      m.searchBorder.color = "0x6d8dffff"
    else
      m.searchBorder.color = "0x777f87ff"
    end if
  else if m.mode = "detail" then
    if m.detail <> invalid then m.heading.text = m.detail.title
    m.subtitle.text = "Explora y reproduce"
  else if m.mode = "library" then
    m.heading.text = "Tu biblioteca"
    m.subtitle.text = "Guardados y escuchados recientemente"
  else
    m.heading.text = m.navNames[m.selectedNav]
    m.subtitle.text = "Explora la música disponible"
  end if
  renderNav()
  if m.mode = "detail" then renderDetail()
end sub

sub renderNav()
  if m.focusZone = "header" then
    m.headerGlass.uri = "pkg:/images/glass-header-focus.png"
  else
    m.headerGlass.uri = "pkg:/images/glass-header.png"
  end if
  m.browse.translation = [64,0]
  m.sideBg.visible = false
  m.sideDivider.visible = false
  m.brand.visible = false
  m.sideHint.visible = false
  m.sideFooter.visible = true
  for i = 0 to m.navNodes.Count() - 1
    m.navNodes[i].expanded = true
    m.navNodes[i].focused = m.focusZone = "nav" and i = m.navIndex
    m.navNodes[i].selected = i = m.selectedNav
  end for
end sub

sub clearGroup(parent as Object)
  while parent.GetChildCount() > 0
    parent.RemoveChildIndex(0)
  end while
end sub

function addLabel(parent as Object, value as String, x as Integer, y as Integer, w as Integer, h as Integer, style as String, color as String) as Object
  label = parent.CreateChild("Label")
  label.translation = [x, y]
  label.width = w
  label.height = h
  label.text = value
  label.color = color
  if style = "LargeBoldSystemFont" then
    label.font = m.heading.font
  else if style = "MediumBoldSystemFont" then
    label.font = m.playingTitle.font
  else
    label.font = m.subtitle.font
  end if
  return label
end function

sub showRows(rows as Object)
  m.rows = rows
  m.rowIndex = 0
  m.colIndex = 0
  m.rowTop = 0
  m.rowOffsets = []
  if rows.Count() > 0 then
    for i = 0 to rows.Count() - 1
      m.rowOffsets.Push(0)
    end for
  end if
  renderRows()
  if rows.Count() > 0 then
    if rows[0].items.Count() > 0 then showSelected(rows[0].items[0])
  else
    m.featureTitle.text = "No hay contenido en esta sección"
    m.featureArtist.text = "Prueba otra categoría o busca música."
    m.featureArt.uri = ""
  end if
end sub

sub renderRows()
  clearGroup(m.rowsLayer)
  m.visibleCards = []
  if m.mode = "home" then
    renderHomeRows()
    return
  end if
  if m.rows.Count() = 0 then
    addLabel(m.rowsLayer, "No hay resultados. Prueba otra búsqueda.", 10, 70, 1400, 90, "LargeSystemFont", "0xb9c3caff")
    return
  end if
  for visibleRow = 0 to rowCapacity() - 1
    rowNumber = m.rowTop + visibleRow
    if rowNumber < m.rows.Count() then
      row = m.rows[rowNumber]
      top = visibleRow * 315
      displayTitle = row.title
      if displayTitle = "Trending songs" then displayTitle = "Canciones en tendencia"
      if displayTitle = "Popular artists" then displayTitle = "Artistas populares"
      addLabel(m.rowsLayer, displayTitle, 6, top, 1350, 49, "LargeBoldSystemFont", "0xffffffff")
      offset = m.rowOffsets[rowNumber]
      visibleCount = cardCapacity()
      lastIndex = offset + visibleCount - 1
      if lastIndex >= row.items.Count() then lastIndex = row.items.Count() - 1
      for column = offset to lastIndex
        item = row.items[column]
        card = CreateObject("roSGNode", "MusicCard")
        card.translation = [8 + (column - offset) * 244, top + 54]
        info = CreateObject("roSGNode", "ContentNode")
        info.title = item.title
        if item.kind = "artist" then
          info.description = "Artista"
        else
          info.description = item.artist
        end if
        info.HDPosterUrl = item.art
        card.itemContent = info
        card.isArtist = item.kind = "artist"
        card.focused = m.focusZone = "cards" and rowNumber = m.rowIndex and column = m.colIndex
        m.rowsLayer.AppendChild(card)
        m.visibleCards.Push({ row: rowNumber, column: column, node: card })
      end for
    end if
  end for
end sub

function rowCapacity() as Integer
  if m.mode = "home" then return 3
  if m.mode = "search" then return 1
  return 2
end function

function cardCapacity() as Integer
  if m.mode = "home" then return 4
  return 7
end function

sub renderHomeRows()
  if m.rows.Count() = 0 then return
  for visibleRow = 0 to 2
    rowNumber = m.rowTop + visibleRow
    if rowNumber < m.rows.Count() then
      row = m.rows[rowNumber]
      offset = m.rowOffsets[rowNumber]
      last = offset + 3
      if last >= row.items.Count() then last = row.items.Count() - 1
      for column = offset to last
        item = row.items[column]
        card = CreateObject("roSGNode", "GlassTile")
        if visibleRow = 0 then
          card.preview = true
          card.translation = [1138 + (column - offset) * 154,0]
        else
          card.translation = [(column - offset) * 445,150 + (visibleRow - 1) * 110]
        end if
        info = CreateObject("roSGNode", "ContentNode")
        info.title = item.title
        info.HDPosterUrl = item.art
        card.itemContent = info
        card.focused = m.focusZone = "cards" and rowNumber = m.rowIndex and column = m.colIndex
        m.rowsLayer.AppendChild(card)
        m.visibleCards.Push({ row: rowNumber,column: column,node: card })
      end for
    end if
  end for
end sub

sub refreshCardFocus()
  for each entry in m.visibleCards
    entry.node.focused = m.focusZone = "cards" and entry.row = m.rowIndex and entry.column = m.colIndex
  end for
  if m.rowIndex < m.rows.Count() then
    if m.colIndex < m.rows[m.rowIndex].items.Count() then showSelected(m.rows[m.rowIndex].items[m.colIndex])
  end if
end sub

sub showSelected(item as Object)
  m.featureTitle.text = item.title
  m.featureArtist.text = item.artist
  if m.mode = "home" then
    m.pendingHomeArt = item.art
    m.homeArtTimer.control = "stop"
    m.homeArtTimer.control = "start"
  end if
  if item.kind = "track" then
    m.featureKind.text = "Mira lo que puedes escuchar"
    if item.duration_ms > 0 then m.featureArtist.text = item.artist + " • " + formatTime(Int(item.duration_ms / 1000))
    m.warmTrack = item
    m.warmTimer.control = "stop"
    m.warmTimer.control = "start"
  else if item.kind = "artist" then
    m.featureKind.text = "ARTISTA • OK PARA ABRIR"
  else if item.kind = "album" then
    m.featureKind.text = "ÁLBUM • OK PARA ABRIR"
  else
    m.featureKind.text = "PLAYLIST • OK PARA ABRIR"
  end if
end sub

sub renderDetail()
  if m.detail = invalid then return
  m.detailArt.uri = m.detail.art
  m.detailTitle.text = m.detail.title
  m.detailMeta.text = m.detail.artist + "  •  " + Str(m.detailTracks.Count()).Trim() + " canciones"
  if m.detail.kind = "artist" then
    m.detailKind.text = "ARTISTA"
  else if m.detail.kind = "album" then
    m.detailKind.text = "ÁLBUM"
  else
    m.detailKind.text = "PLAYLIST"
  end if
  for i = 0 to 2
    action = m.top.FindNode("detailAction" + Str(i).Trim())
    if m.focusZone = "detailActions" and m.detailActionIndex = i then
      action.uri = "pkg:/images/glass-button-focus.png"
      action.opacity = 1
    else if i = 0 then
      action.uri = "pkg:/images/glass-button-focus.png"
      action.opacity = 0.7
    else
      action.uri = "pkg:/images/glass-button.png"
      action.opacity = 1
    end if
  end for
  if isFavorite(m.detail.id) then
    m.detailFav.text = "GUARDADO"
  else
    m.detailFav.text = "GUARDAR"
  end if
  clearGroup(m.tracksLayer)
  if m.detailTracks.Count() = 0 then
    addLabel(m.tracksLayer, "Cargando canciones o sin resultados...", 12, 18, 1380, 55, "MediumSystemFont", "0xb9c3caff")
    return
  end if
  for visibleIndex = 0 to 4
    index = m.trackTop + visibleIndex
    if index < m.detailTracks.Count() then
      track = m.detailTracks[index]
      node = CreateObject("roSGNode", "TrackItem")
      node.translation = [0, visibleIndex * 69]
      node.numberText = Str(index + 1).Trim()
      node.titleText = track.title
      node.artistText = track.artist
      node.durationText = formatTime(Int(track.duration_ms / 1000))
      node.focused = m.focusZone = "tracks" and index = m.trackIndex
      m.tracksLayer.AppendChild(node)
    end if
  end for
end sub

sub renderMini()
  if m.currentTrack <> invalid then
    m.headerArt.uri = m.currentTrack.art
    m.headerTitle.text = m.currentTrack.title
    m.headerArtist.text = m.currentTrack.artist
  end if
  m.miniFocus.visible = m.focusZone = "mini"
  if m.focusZone = "mini" then
    positions = [828, 944, 1057, 1432, 1667]
    widths = [94,94,94,94,94]
    m.miniFocus.translation = [positions[m.miniIndex], 14]
    m.miniFocus.width = widths[m.miniIndex]
  end if
  if m.audio.state = "playing" then
    m.miniPlay.uri = "pkg:/images/control-pause.png"
    m.fullPlay.uri = "pkg:/images/control-pause.png"
  else
    m.miniPlay.uri = "pkg:/images/control-play.png"
    m.fullPlay.uri = "pkg:/images/control-play.png"
  end if
end sub

sub renderFull()
  m.fullPlayer.visible = m.focusZone = "player" or m.focusZone = "queue"
  if m.currentTrack = invalid then return
  m.fullArt.uri = m.currentTrack.art
  m.fullBackdrop.uri = m.dynamicBackdrop
  m.fullTitle.text = m.currentTrack.title
  m.fullArtist.text = m.currentTrack.artist
  m.fullAlbum.text = "RMusic • Música en línea"
  m.fullFavorite.uri = "pkg:/images/control-heart.png"
  if isFavorite(m.currentTrack.id) then m.fullFavorite.uri = "pkg:/images/control-heart-filled.png"
  actions = [m.fullShuffle,m.fullRepeat,m.fullFavorite,m.fullQueue,m.fullLyrics]
  for each action in actions
    action.blendColor = "0xcbd6e5ff"
  end for
  if m.shuffle then m.fullShuffle.blendColor = m.accent
  if m.repeatMode > 0 then m.fullRepeat.blendColor = m.accent
  if isFavorite(m.currentTrack.id) then m.fullFavorite.blendColor = m.accent
  m.fullProgressBack.color = "0xffffff40"
  primary = m.focusZone = "player" and m.fullIndex < 3
  extras = m.focusZone = "player" and m.fullIndex >= 3 and m.fullIndex <= 7
  if primary then
    target = [m.fullIndex * 154, 0]
    moveFocusPlate(m.fullFocus, m.fullFocusAnimation, m.fullFocusMove, target)
  end if
  if extras then
    target = [1019 + (m.fullIndex - 3) * 140,789]
    moveFocusPlate(m.fullActionFocus,m.actionFocusAnimation,m.actionFocusMove,target)
    actions[m.fullIndex - 3].blendColor = "0xffffffff"
  end if
  m.fullFocus.visible = primary
  m.fullActionFocus.visible = extras
  if m.focusZone = "player" and m.fullIndex = 8 then m.fullProgressBack.color = m.accent
  captions = ["Anterior","Pausar / reproducir","Siguiente","Aleatorio","Repetir","Guardar en favoritos","Cola de reproducción","Letra sincronizada","Izquierda / derecha: adelantar o retroceder"]
  m.fullHint.text = captions[m.fullIndex]
  if m.fullIndex = 4 and m.repeatMode = 2 then m.fullHint.text = "Repetir esta canción"
  if m.fullIndex = 5 and isFavorite(m.currentTrack.id) then m.fullHint.text = "Quitar de favoritos"
  m.queuePanel.visible = m.focusZone = "queue"
  if m.focusZone = "queue" then renderQueue()
end sub

sub renderQueue()
  clearGroup(m.queueItems)
  if m.queue.Count() = 0 then
    addLabel(m.queueItems, "La cola está vacía", 0, 0, 460, 60, "MediumSystemFont", "0xb9c3caff")
    return
  end if
  top = m.queueCursor - 4
  if top < 0 then top = 0
  for index = top to m.queue.Count() - 1
    if index - top > 8 then exit for
    item = m.queue[index]
    color = "0xb9c3caff"
    if index = m.queueCursor then color = "0x6d8dffff"
    addLabel(m.queueItems, Str(index + 1).Trim() + ". " + item.title, 0, (index - top) * 68, 468, 55, "MediumBoldSystemFont", color)
  end for
end sub

sub renderKeyboard()
  m.keyboardOverlay.visible = m.focusZone = "keyboard"
  m.keyboardText.text = m.keyboardValue
  for i = 0 to m.keyNodes.Count() - 1
    m.keyNodes[i].focused = i = m.keyboardIndex
  end for
end sub


sub moveFocusPlate(plate as Object, animation as Object, interpolator as Object, target as Object)
  origin = plate.translation
  if origin[0] = target[0] and origin[1] = target[1] then return
  animation.control = "stop"
  if plate.visible then
    interpolator.keyValue = [origin,target]
    animation.control = "start"
  else
    plate.translation = target
  end if
end sub
