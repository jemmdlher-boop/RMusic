sub init()
    m.keyboard = m.top.FindNode("keyboard")
    m.chips = m.top.FindNode("chips")
    m.results = m.top.FindNode("results")
    m.status = m.top.FindNode("status")
    m.spinner = m.top.FindNode("spinner")
    m.spinner.scaleRotateCenter = [48, 48]
    m.spin = m.top.FindNode("spin")
    m.debounce = m.top.FindNode("debounce")
    m.filters = ["all", "tracks", "albums", "artists", "playlists"]
    m.filter = "all"
    m.chips.buttons = [
        { id: "all", text: "Todo", active: true }
        { id: "tracks", text: "Canciones" }
        { id: "albums", text: "Álbumes" }
        { id: "artists", text: "Artistas" }
        { id: "playlists", text: "Playlists" }
    ]
    m.chips.ObserveField("selected", "onChip")
    m.keyboard.ObserveField("text", "onText")
    m.debounce.ObserveField("fire", "runSearch")
    m.results.ObserveField("itemSelected", "onSelected")
    m.lastQuery = ""
    m.items = []
end sub

sub onFocusIn()
    m.keyboard.SetFocus(true)
end sub

sub onText()
    m.debounce.control = "stop"
    m.debounce.control = "start"
end sub

sub onChip()
    id = m.chips.selected
    m.filter = id
    for each f in m.filters
        m.chips.callFunc("updateButton", { id: f, changes: { active: f = id } })
    end for
    m.lastQuery = ""
    runSearch()
end sub

sub runSearch()
    text = m.keyboard.text.Trim()
    if Len(text) < 2 then
        m.status.text = "Busca canciones, álbumes, artistas y playlists."
        m.status.visible = true
        m.results.content = invalid
        m.items = []
        return
    end if
    key = m.filter + "|" + text
    if key = m.lastQuery then return
    m.lastQuery = key
    m.status.visible = false
    m.spinner.visible = true
    m.spin.control = "start"
    task = CreateObject("roSGNode", "EngineTask")
    task.ObserveField("result", "onResult")
    task.request = { op: "search", text: text, filter: m.filter }
    task.control = "run"
    m.task = task
end sub

sub onResult(event as Object)
    ' El resultado llega con el evento: m.task pudo reemplazarse por una tarea más nueva.
    res = event.GetData()
    if not RM_IsAA(res) then return
    ' Solo cuenta la respuesta de la búsqueda más reciente.
    if res.filter + "|" + res.text <> m.lastQuery then return
    m.spinner.visible = false
    m.spin.control = "stop"
    if not res.ok then
        m.status.text = "No se pudo buscar: " + res.error
        m.status.visible = true
        m.lastQuery = ""
        return
    end if
    m.items = res.data
    content = CreateObject("roSGNode", "ContentNode")
    for each item in m.items
        node = RM_ItemNode(content, item, true)
        if item.type <> "track" then node.description = RM_Subtitle(item)
    end for
    m.results.content = content
    if m.items.Count() = 0 then
        m.status.text = "Sin resultados para " + Chr(34) + res.text + Chr(34)
        m.status.visible = true
    end if
end sub

sub onSelected()
    i = m.results.itemSelected
    if i < 0 or i >= m.items.Count() then return
    item = m.items[i]
    if item.type = "track" then
        tracks = []
        start = 0
        for each it in m.items
            if it.type = "track" then
                if it.id = item.id then start = tracks.Count()
                tracks.Push(it)
            end if
        end for
        m.top.action = { type: "play", tracks: tracks, index: start }
    else
        m.top.action = { type: "open", item: item }
    end if
end sub

function hasResults() as Boolean
    return m.results.content <> invalid and m.results.content.GetChildCount() > 0
end function

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if m.keyboard.IsInFocusChain() then
        if key = "right" then
            m.chips.SetFocus(true)
            return true
        end if
        return false
    end if
    if m.chips.IsInFocusChain() then
        if key = "down" and hasResults() then
            m.results.SetFocus(true)
            return true
        else if key = "left" or key = "back" then
            m.keyboard.SetFocus(true)
            return true
        end if
        return false
    end if
    if m.results.IsInFocusChain() then
        if key = "up" then
            m.chips.SetFocus(true)
            return true
        else if key = "left" or key = "back" then
            m.keyboard.SetFocus(true)
            return true
        else if key = "options" then
            i = m.results.itemFocused
            if i >= 0 and i < m.items.Count() then m.top.action = { type: "options", item: m.items[i] }
            return true
        end if
    end if
    return false
end function
