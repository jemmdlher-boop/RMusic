sub init()
    m.bg = m.top.FindNode("bg")
    m.cover = m.top.FindNode("cover")
    m.playing = m.top.FindNode("playing")
    m.title = m.top.FindNode("title")
    m.subtitle = m.top.FindNode("subtitle")
    m.extra = m.top.FindNode("extra")
    onLayout()
end sub

sub onLayout()
    w = m.top.width
    m.bg.width = w
    m.bg.height = m.top.height
    m.title.width = w - 116 - 150
    m.subtitle.width = w - 116 - 150
    m.extra.translation = [w - 140, 34]
end sub

sub onContent()
    c = m.top.itemContent
    if c = invalid then return
    m.cover.uri = c.HDPosterUrl
    m.title.text = c.title
    m.subtitle.text = c.description
    m.extra.text = c.ShortDescriptionLine2
    isPlaying = false
    if c.HasField("playing") then isPlaying = c.playing
    m.playing.visible = isPlaying
    if isPlaying then
        m.cover.opacity = 0.35
        m.title.color = "0x19D9FFFF"
    else
        m.cover.opacity = 1
        m.title.color = "0xFFFFFFFF"
    end if
end sub

sub onFocus()
    p = m.top.focusPercent
    if not m.top.listHasFocus then p = 0
    m.bg.opacity = p
end sub
