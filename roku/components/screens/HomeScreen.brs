sub init()
    m.rows = m.top.FindNode("rows")
    m.greeting = m.top.FindNode("greeting")
    m.notice = m.top.FindNode("notice")
    m.spinner = m.top.FindNode("spinner")
    m.spinner.scaleRotateCenter = [48, 48]
    m.spin = m.top.FindNode("spin")
    m.rows.ObserveField("rowItemSelected", "onSelected")
    m.rows.ObserveField("rowItemFocused", "onFocused")
    for each id in ["heroBack", "heroTint", "heroCover", "heroShadow", "heroText", "heroKind", "heroTitle", "heroSub", "heroAction", "heroPill", "heroIn", "heroTimer"]
        m[id] = m.top.FindNode(id)
    end for
    m.heroTimer.ObserveField("fire", "onHeroTimer")
    m.heroId = ""
    m.loaded = false
    m.greeting.text = LocalGreeting()
    load()
end sub

function LocalGreeting() as String
    hour = CreateObject("roDateTime")
    hour.ToLocalTime()
    h = hour.GetHours()
    if h < 12 then return "Buenos días"
    if h < 19 then return "Buenas tardes"
    return "Buenas noches"
end function

sub load()
    m.notice.visible = false
    m.spinner.visible = true
    m.spin.control = "start"
    m.task = CreateObject("roSGNode", "EngineTask")
    m.task.ObserveField("result", "onResult")
    m.task.request = { op: "home" }
    m.task.control = "run"
end sub

sub onResult(event as Object)
    ' El resultado llega con el evento: m.task pudo reemplazarse por una tarea más nueva.
    res = event.GetData()
    if not RM_IsAA(res) then return
    m.spinner.visible = false
    m.spin.control = "stop"
    content = CreateObject("roSGNode", "ContentNode")
    ' Seguir escuchando: la cola guardada, empezando por la canción en la que iba.
    m.saved = RM_LoadQueue()
    m.resumeRow = invalid
    if m.saved <> invalid then
        row = content.CreateChild("ContentNode")
        row.title = "Seguir escuchando"
        m.resumeRow = row
        n = m.saved.tracks.Count()
        for k = 0 to n - 1
            if k < 12 then
                item = m.saved.tracks[(m.saved.index + k) mod n]
                node = RM_ItemNode(row, item)
                if k = 0 and m.saved.position > 3 then node.description = "Ibas en " + RM_Clock(m.saved.position * 1000) + " · " + item.artists
            end if
        end for
    end if
    recent = RM_LoadList("recent")
    if recent.Count() > 0 then
        row = content.CreateChild("ContentNode")
        row.title = "Escuchado recientemente"
        for each item in recent
            RM_ItemNode(row, item)
        end for
    end if
    if res.ok then
        if RM_Str(res, ["data", "greeting"]) <> "" then m.greeting.text = res.data.greeting
        for each section in res.data.sections
            row = content.CreateChild("ContentNode")
            row.title = section.title
            for each item in section.items
                RM_ItemNode(row, item)
            end for
        end for
    end if
    if content.GetChildCount() = 0 then
        m.notice.text = "No se pudo cargar Inicio." + Chr(10) + RM_Str(res, ["error"]) + Chr(10) + Chr(10) + "Pulsa OK para reintentar."
        m.notice.visible = true
        m.loaded = false
    else
        m.loaded = true
        m.rows.content = content
        first = content.GetChild(0).GetChild(0)
        if first <> invalid then showHero(first.item)
        if not res.ok then
            m.notice.visible = false
            m.top.action = { type: "toast", text: "Inicio sin conexión: " + RM_Str(res, ["error"]) }
        end if
    end if
    if m.top.IsInFocusChain() then onFocusIn()
end sub

' El escaparate sigue al elemento enfocado (con una pausa corta para no cargar portadas de más
' mientras se recorre la fila).
sub onFocused()
    m.heroTimer.control = "stop"
    m.heroTimer.control = "start"
end sub

sub onHeroTimer()
    sel = m.rows.rowItemFocused
    if sel = invalid or sel.Count() < 2 or m.rows.content = invalid then return
    row = m.rows.content.GetChild(sel[0])
    if row = invalid then return
    node = row.GetChild(sel[1])
    if node <> invalid then showHero(node.item)
end sub

sub showHero(item as Object)
    key = RM_Str(item, ["type"]) + ":" + RM_Str(item, ["id"])
    if key = m.heroId then return
    m.heroId = key
    cover = RM_Str(item, ["cover"])
    m.heroCover.uri = cover.Replace("ab67616d00001e02", "ab67616d0000b273")
    m.heroBack.uri = cover
    m.heroKind.text = RM_Kind(item)
    m.heroTitle.text = RM_Str(item, ["name"])
    m.heroSub.text = RM_Subtitle(item, true)
    ' El botón y el texto bajan si el título ocupa dos líneas.
    extra = 0
    if m.heroTitle.BoundingRect().height > 90 then extra = 72
    m.heroSub.translation = [0, 130 + extra]
    m.top.FindNode("heroButton").translation = [0, 200 + extra]
    m.top.FindNode("heroHint").translation = [0, 282 + extra]
    if item.type = "track" then
        m.heroAction.text = "Reproducir"
    else
        m.heroAction.text = "Abrir"
    end if
    color = RM_Str(item, ["color"])
    if color <> "" then
        m.heroTint.color = RM_Mix(color, 0, 0.2)
        m.heroTint.opacity = 0.45
    else
        m.heroTint.opacity = 0
    end if
    smooth = false
    if m.global.HasField("smooth") then smooth = m.global.smooth
    if smooth then
        m.heroIn.control = "stop"
        m.heroIn.control = "start"
    else
        m.heroText.opacity = 1
        m.heroText.translation = [760, 150]
        m.heroCover.opacity = 1
        m.top.FindNode("heroShadow").opacity = 1
        m.heroBack.opacity = 0.6
    end if
end sub

sub onFocusIn()
    if m.loaded then
        m.rows.SetFocus(true)
    else
        m.top.SetFocus(true)
    end if
end sub

sub onSelected()
    sel = m.rows.rowItemSelected
    row = m.rows.content.GetChild(sel[0])
    if row = invalid then return
    node = row.GetChild(sel[1])
    if node = invalid then return
    item = node.item
    if m.resumeRow <> invalid and row.IsSameNode(m.resumeRow) then
        n = m.saved.tracks.Count()
        position = 0
        if sel[1] = 0 then position = m.saved.position
        m.top.action = { type: "resume", tracks: m.saved.tracks, index: (m.saved.index + sel[1]) mod n, position: position }
        return
    end if
    if item.type = "track" then
        ' Una canción de una sección se reproduce con el resto de canciones de esa sección.
        tracks = []
        start = 0
        for i = 0 to row.GetChildCount() - 1
            it = row.GetChild(i).item
            if it.type = "track" then
                if i = sel[1] then start = tracks.Count()
                tracks.Push(it)
            end if
        end for
        m.top.action = { type: "play", tracks: tracks, index: start }
    else
        m.top.action = { type: "open", item: item }
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if key = "OK" and not m.loaded then
        load()
        return true
    end if
    if key = "options" and m.loaded then
        sel = m.rows.rowItemFocused
        if sel <> invalid and sel.Count() = 2 then
            row = m.rows.content.GetChild(sel[0])
            if row <> invalid and row.GetChild(sel[1]) <> invalid then
                m.top.action = { type: "options", item: row.GetChild(sel[1]).item }
                return true
            end if
        end if
    end if
    return false
end function
