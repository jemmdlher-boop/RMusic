sub init()
    m.pill = m.top.FindNode("pill")
    m.mark = m.top.FindNode("mark")
    m.icon = m.top.FindNode("icon")
    m.label = m.top.FindNode("label")
    if m.global.HasField("navCollapsed") then m.global.ObserveField("navCollapsed", "onFocus")
end sub

sub onContent()
    c = m.top.itemContent
    if c = invalid then return
    m.label.text = c.title
    m.icon.uri = c.HDPosterUrl
    onFocus()
end sub

sub onFocus()
    c = m.top.itemContent
    current = false
    if c <> invalid and c.HasField("current") then current = c.current
    p = m.top.focusPercent
    if not m.top.listHasFocus then p = 0
    collapsed = false
    if m.global.HasField("navCollapsed") then collapsed = m.global.navCollapsed
    ' Plegado: solo el icono (la píldora se vuelve un círculo y el nombre desaparece).
    if collapsed then
        m.pill.width = 68
        m.label.opacity = 0
    else
        m.pill.width = 236
        m.label.opacity = 1
    end if
    m.pill.opacity = p
    m.mark.visible = current and p < 0.5
    if p > 0.5 then
        m.label.color = "0x07060CFF"
        m.icon.blendColor = "0x07060CFF"
    else if current then
        m.label.color = "0xFFFFFFFF"
        m.icon.blendColor = "0x19D9FFFF"
    else
        m.label.color = "0xB4AEC4FF"
        m.icon.blendColor = "0xB4AEC4FF"
    end if
end sub
