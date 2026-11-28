sub init()
    m.holder = m.top.FindNode("holder")
    m.items = []
    m.skipBuild = false
    m.top.ObserveField("focusedChild", "onFocusChange")
end sub

sub onFocusChange()
    m.top.hasFocus = m.top.HasFocus() or m.top.IsInFocusChain()
end sub

sub build()
    if m.skipBuild = true then
        m.skipBuild = false
        return
    end if
    m.holder.RemoveChildrenIndex(m.holder.GetChildCount(), 0)
    m.items = []
    x = 0
    h = m.top.height
    for each b in m.top.buttons
        g = m.holder.CreateChild("Group")
        hasText = RM_Str(b, ["text"]) <> ""
        size = h
        if RM_True(b.big) then size = Int(h * 1.3)
        y = Int((h - size) / 2)
        bg = g.CreateChild("Poster")
        icon = invalid
        label = invalid
        if hasText then
            label = g.CreateChild("Label")
            label.font = RM_Font(28, true)
            label.text = b.text
            textWidth = label.BoundingRect().width
            iconSpace = 0
            if RM_Str(b, ["icon"]) <> "" then iconSpace = 46
            w = Int(textWidth) + 64 + iconSpace
            bg.uri = "pkg:/images/pill.9.png"
            bg.width = w
            bg.height = size
            label.translation = [32 + iconSpace, y]
            label.height = size
            label.vertAlign = "center"
            if RM_Str(b, ["icon"]) <> "" then
                icon = g.CreateChild("Poster")
                icon.uri = "pkg:/images/ic_" + b.icon + ".png"
                icon.width = 36
                icon.height = 36
                icon.translation = [30, y + Int((size - 36) / 2)]
            end if
        else
            w = size
            bg.uri = "pkg:/images/circle.png"
            bg.width = size
            bg.height = size
            icon = g.CreateChild("Poster")
            icon.uri = "pkg:/images/ic_" + RM_Str(b, ["icon"]) + ".png"
            iconSize = Int(size * 0.5)
            icon.width = iconSize
            icon.height = iconSize
            icon.translation = [Int((size - iconSize) / 2), y + Int((size - iconSize) / 2)]
        end if
        bg.translation = [0, y]
        g.translation = [x, 0]
        m.items.Push({ bg: bg, icon: icon, label: label, data: b, width: w })
        x = x + w + m.top.spacing
    end for
    total = x - m.top.spacing
    if total < 0 then total = 0
    m.top.totalWidth = total
    if m.top.centerWidth > 0 then
        m.holder.translation = [Int((m.top.centerWidth - total) / 2), 0]
    else
        m.holder.translation = [0, 0]
    end if
    if m.top.focusedIndex >= m.items.Count() then m.top.focusedIndex = 0
    paint()
end sub

sub paint()
    focused = m.top.hasFocus
    for i = 0 to m.items.Count() - 1
        it = m.items[i]
        isFocused = focused and i = m.top.focusedIndex
        active = RM_True(it.data.active)
        hasText = it.label <> invalid
        if isFocused then
            it.bg.blendColor = "0xFFFFFFFF"
            it.bg.opacity = 1
            fg = "0x07060CFF"
        else if hasText then
            if active then
                it.bg.blendColor = "0x19D9FFFF"
                it.bg.opacity = 1
                fg = "0x07060CFF"
            else
                it.bg.blendColor = "0xFFFFFFFF"
                it.bg.opacity = 0.14
                fg = "0xFFFFFFFF"
            end if
        else
            it.bg.blendColor = "0xFFFFFFFF"
            it.bg.opacity = 0.0
            if active then
                fg = "0x19D9FFFF"
            else
                fg = "0xFFFFFFFF"
            end if
            if RM_True(it.data.big) then
                it.bg.opacity = 0.18
            end if
        end if
        if isFocused and not hasText and active then fg = "0x0A7FA0FF"
        if it.label <> invalid then it.label.color = fg
        if it.icon <> invalid then it.icon.blendColor = fg
    end for
end sub

' Cambia un botón (icono, texto o activo) sin reconstruir la fila.
' params: { id, changes: { icon, text, active } }
sub updateButton(params as Object)
    id = params.id
    changes = params.changes
    list = m.top.buttons
    for i = 0 to list.Count() - 1
        if list[i].id = id then
            for each k in changes
                list[i][k] = changes[k]
            end for
            if m.items.Count() > i then
                m.items[i].data = list[i]
                if RM_Str(changes, ["icon"]) <> "" and m.items[i].icon <> invalid then m.items[i].icon.uri = "pkg:/images/ic_" + changes.icon + ".png"
                if RM_Str(changes, ["text"]) <> "" and m.items[i].label <> invalid then m.items[i].label.text = changes.text
            end if
        end if
    end for
    m.skipBuild = true
    m.top.buttons = list
    paint()
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press or m.top.passive then return false
    count = m.items.Count()
    if key = "right" then
        if m.top.focusedIndex < count - 1 then
            m.top.focusedIndex = m.top.focusedIndex + 1
            return true
        end if
        return false
    else if key = "left" then
        if m.top.focusedIndex > 0 then
            m.top.focusedIndex = m.top.focusedIndex - 1
            return true
        end if
        return false
    else if key = "OK" then
        if count > 0 then m.top.selected = m.items[m.top.focusedIndex].data.id
        return true
    end if
    return false
end function
