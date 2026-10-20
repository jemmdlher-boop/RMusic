sub initAccount()
  m.accountToken = ""
  m.accountProfile = {}
  m.accountPlaylists = []
  m.accountPending = invalid
  m.accountPairAllowed = false
  m.accountBusy = false
  m.accountIndex = 0
  m.accountTicks = 0
  registry = CreateObject("roRegistrySection", "RMusicAccount")
  saved = registry.Read("session")
  if saved <> invalid and saved <> "" then
    session = ParseJson(saved)
    if session <> invalid then
      now = CreateObject("roDateTime").AsSeconds() * 1000.0
      if session.expiresAt > now then
        m.accountToken = session.token
        m.accountProfile = session.profile
      end if
    end if
  end if
  m.accountTimer = m.top.FindNode("accountTimer")
  m.accountTimer.ObserveField("fire", "onAccountTimer")
  m.accountTimer.control = "start"
end sub

sub openAccount()
  m.accountReturnZone = m.focusZone
  m.focusZone = "account"
  m.accountIndex = 0
  m.accountMessage = "Desde Android: Ajustes > Cuenta > Vincular PC o Roku"
  renderAccount()
end sub

sub renderAccount()
  m.top.FindNode("accountPanel").visible = m.focusZone = "account"
  title = "Tu cuenta de RMusic"
  info = m.accountMessage
  labels = ["Vincular cuenta", "Buscar en Wi-Fi", "Cerrar"]
  if m.accountToken <> "" then
    title = m.accountProfile.email
    labels = ["Sincronizar", "Cerrar sesión", "Volver"]
  else if m.accountPending <> invalid then
    title = m.accountPending.userCode
    info = "Escribe este código en Android. Caduca en 10 minutos."
    labels = ["Esperando autorización", "Buscar en Wi-Fi", "Cancelar"]
  end if
  m.top.FindNode("accountHeading").text = title
  m.top.FindNode("accountInfo").text = info
  for i = 0 to 2
    m.top.FindNode("accountButton" + i.ToStr()).text = labels[i]
    if i = m.accountIndex then
      m.top.FindNode("accountButton" + i.ToStr()).color = "0xffffffff"
    else
      m.top.FindNode("accountButton" + i.ToStr()).color = "0xa5b1c5ff"
    end if
  end for
end sub

sub accountRequest(action as String, method as String, body as Object)
  task = CreateObject("roSGNode", "ApiTask")
  m.requestNumber = m.requestNumber + 1
  task.id = "account_" + m.requestNumber.ToStr()
  task.endpoint = m.cloudBase + "/api/account/" + action
  task.tag = "account:" + action
  task.method = method
  task.authorization = m.accountToken
  if method <> "GET" then task.body = FormatJson(body)
  task.ObserveField("response", "onApiResponse")
  m.tasks.Push(task)
  task.control = "RUN"
end sub

sub onAccountTimer()
  if m.accountBusy then return
  if m.accountPending <> invalid then
    m.accountBusy = true
    accountRequest("poll", "POST", { deviceCode: m.accountPending.deviceCode })
  else if m.accountToken <> "" then
    m.accountTicks = m.accountTicks + 1
    if m.accountTicks >= 4 then
      m.accountTicks = 0
      m.accountBusy = true
      accountRequest("library", "GET", {})
    end if
  end if
end sub

sub onAccountResponse(result as Object)
  m.accountBusy = false
  if not result.ok then
    m.accountMessage = result.error
    if result.status = 410 then m.accountPending = invalid
    if result.status = 401 then clearAccount()
    if m.focusZone = "account" then renderAccount()
    return
  end if
  data = result.data
  if result.tag = "account:pair" then
    if not m.accountPairAllowed then return
    m.accountPending = data
  else if result.tag = "account:poll" then
    if not m.accountPairAllowed then return
    if data.pending = true then return
    m.accountToken = data.token
    m.accountProfile = data.profile
    m.accountPending = invalid
    registry = CreateObject("roRegistrySection", "RMusicAccount")
    registry.Write("session", FormatJson(data))
    registry.Flush()
    m.accountMessage = "Cuenta vinculada. Tus playlists aparecen en Biblioteca."
    accountRequest("library", "GET", {})
  else if result.tag = "account:logout" then
    clearAccount()
  else if result.tag = "account:library" then
    m.accountPlaylists = []
    if data.state <> invalid and data.state.playlists <> invalid then
      for each list in data.state.playlists
        if not list.deleted then
          tracks = []
          for each track in list.tracks
            source = track.source
            if source = "" or source = "rmusic-spotify-youtube" then source = "spotify-web"
            id = track.id
            if id = "" then id = "match-" + tracks.Count().ToStr() + "-" + list.id
            tracks.Push({ id: source + ":track:" + id, kind: "track", title: track.title,
              artist: track.artist, art: track.art, duration_ms: track.durationMs, accountMatch: track.id = "" })
          end for
          art = ""
          if tracks.Count() > 0 then art = tracks[0].art
          m.accountPlaylists.Push({ id: "account:" + list.id, kind: "playlist", title: list.name,
            artist: "Tu cuenta", art: art, accountTracks: tracks })
        end if
      end for
    end if
    m.accountMessage = "Playlists sincronizadas. Abre Biblioteca para escucharlas."
    if m.focusZone <> "account" and (m.mode = "library" or (m.mode = "category" and m.selectedNav = 3)) then
      oldZone = m.focusZone
      oldNav = m.navIndex
      m.navIndex = m.selectedNav
      openNav()
      m.navIndex = oldNav
      m.focusZone = oldZone
      renderNav()
    end if
  end if
  if m.focusZone = "account" then renderAccount()
end sub

sub clearAccount()
  m.accountPairAllowed = false
  m.accountToken = ""
  m.accountProfile = {}
  m.accountPlaylists = []
  m.accountPending = invalid
  registry = CreateObject("roRegistrySection", "RMusicAccount")
  registry.Delete("session")
  registry.Flush()
end sub

function accountKey(key as String) as Boolean
  if key = "back" then
    m.accountPairAllowed = false
    m.accountPending = invalid
    m.focusZone = m.accountReturnZone
    renderAccount()
  else if key = "left" then
    m.accountIndex = (m.accountIndex + 2) mod 3
    renderAccount()
  else if key = "right" then
    m.accountIndex = (m.accountIndex + 1) mod 3
    renderAccount()
  else if key = "OK" then
    if m.accountIndex = 2 then
      m.accountPairAllowed = false
      m.accountPending = invalid
      m.focusZone = m.accountReturnZone
      renderAccount()
    else if m.accountIndex = 1 then
      if m.accountToken <> "" then
        accountRequest("logout", "POST", {})
        clearAccount()
        renderAccount()
      else
        beginConnectDiscovery()
        m.accountMessage = "Buscando RMusic en tu Wi-Fi..."
        renderAccount()
      end if
    else if not m.accountBusy then
      if m.accountToken <> "" then
        m.accountBusy = true
        accountRequest("library", "GET", {})
      else if m.accountPending = invalid then
        m.accountPairAllowed = true
        m.accountBusy = true
        accountRequest("pair", "POST", { label: "RMusic Roku" })
      end if
    end if
  end if
  return true
end function
