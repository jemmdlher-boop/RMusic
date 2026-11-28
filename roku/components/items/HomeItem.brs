sub init()
    m.cover = m.top.FindNode("cover")
    m.ring = m.top.FindNode("ring")
    m.title = m.top.FindNode("title")
    m.subtitle = m.top.FindNode("subtitle")
end sub

sub onContent()
    c = m.top.itemContent
    if c = invalid then return
    m.cover.uri = c.HDPosterUrl
    m.title.text = c.title
    m.subtitle.text = c.description
end sub

sub onFocus()
    p = m.top.focusPercent
    if not m.top.rowListHasFocus then p = 0
    m.ring.opacity = p
    s = 1 + 0.06 * p
    ' Sin Alta fluidez la tarjeta no crece (menos trabajo para teles lentas).
    smooth = false
    if m.global.HasField("smooth") then smooth = m.global.smooth
    if not smooth then s = 1
    m.cover.scaleRotateCenter = [120, 120]
    m.cover.scale = [s, s]
    m.ring.scaleRotateCenter = [128, 128]
    m.ring.scale = [s, s]
    if p > 0.5 then
        m.title.color = "0x19D9FFFF"
    else
        m.title.color = "0xFFFFFFFF"
    end if
end sub
