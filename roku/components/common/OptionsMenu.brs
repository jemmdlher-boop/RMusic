sub init()
    m.panel = m.top.FindNode("panel")
    m.titleLabel = m.top.FindNode("titleLabel")
    m.list = m.top.FindNode("list")
    m.list.ObserveField("itemSelected", "onSelected")
    m.top.ObserveField("focusedChild", "onFocusIn")
end sub

sub onFocusIn()
    if m.top.HasFocus() then m.list.SetFocus(true)
end sub

sub onTitle()
    layout()
end sub

sub onOptions()
    content = CreateObject("roSGNode", "ContentNode")
    for each o in m.top.options
        n = content.CreateChild("ContentNode")
        n.title = o.text
    end for
    m.list.content = content
    m.list.jumpToItem = 0
    layout()
end sub

sub layout()
    count = 0
    if m.top.options <> invalid then count = m.top.options.Count()
    titleH = 0
    if m.top.title <> "" then
        m.titleLabel.text = m.top.title
        titleH = 110
    else
        m.titleLabel.text = ""
    end if
    h = 60 + titleH + count * 72
    top = Int((1080 - h) / 2)
    m.panel.height = h
    m.panel.translation = [580, top]
    m.titleLabel.translation = [630, top + 36]
    m.list.translation = [620, top + 30 + titleH]
    m.list.numRows = count
end sub

sub onSelected()
    i = m.list.itemSelected
    if i >= 0 and i < m.top.options.Count() then
        m.top.chosen = { id: m.top.options[i].id, context: m.top.context }
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if key = "back" or key = "options" then
        m.top.closed = true
        return true
    end if
    ' El menú se queda con todas las teclas mientras está abierto.
    return true
end function
