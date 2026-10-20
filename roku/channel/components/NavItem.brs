sub init()
  m.bg = m.top.FindNode("bg")
  m.bar = m.top.FindNode("bar")
  m.icon = m.top.FindNode("icon")
  m.caption = m.top.FindNode("caption")
  m.visual = m.top.FindNode("navVisual")
  m.animation = m.top.FindNode("navAnimation")
  m.interpolator = m.top.FindNode("navScale")
  m.wasFocused = false
end sub

sub refresh()
  m.icon.uri = m.top.iconUri
  m.caption.text = m.top.labelText
  m.bg.width = m.top.navWidth
  m.visual.scaleRotateCenter = [m.top.navWidth / 2,38]
  m.caption.width = m.top.navWidth - 64
  m.caption.visible = not m.top.compact or m.top.focused
  if m.top.compact then
    m.caption.translation = [-78,86]
    m.caption.width = 226
    m.caption.horizAlign = "center"
    m.icon.translation = [(m.top.navWidth - 34) / 2,21]
  end if
  m.bg.visible = m.top.focused
  m.bar.visible = m.top.selected
  if m.top.focused then
    m.icon.blendColor = "0xffffffff"
    m.caption.color = "0xffffffff"
  else
    if m.top.selected then
      m.icon.blendColor = "0xadc0ffff"
      m.caption.color = "0xffffffff"
    else
      m.icon.blendColor = "0xbac4caff"
      m.caption.color = "0xbac4caff"
    end if
  end if
  if m.wasFocused <> m.top.focused then
    m.animation.control = "stop"
    if m.top.focused then target = [1.04,1.04] else target = [1,1]
    m.interpolator.keyValue = [m.visual.scale,target]
    m.animation.control = "start"
    m.wasFocused = m.top.focused
  end if
end sub
