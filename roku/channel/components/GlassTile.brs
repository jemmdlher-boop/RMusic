sub init()
  m.glass = m.top.FindNode("glass")
  m.cover = m.top.FindNode("cover")
  m.title = m.top.FindNode("title")
  m.visual = m.top.FindNode("tileVisual")
  m.animation = m.top.FindNode("focusAnimation")
  m.interpolator = m.top.FindNode("scaleInterpolator")
  m.wasFocused = false
end sub

sub refresh()
  if m.top.itemContent <> invalid then
    m.cover.uri = m.top.itemContent.HDPosterUrl
    m.title.text = m.top.itemContent.title
  end if
  name = "glass-tile"
  if m.top.preview then
    name = "glass-album-preview"
    m.glass.width = 136
    m.glass.height = 136
    m.cover.translation = [7,7]
    m.cover.width = 122
    m.cover.height = 122
    m.visual.scaleRotateCenter = [68,68]
  end if
  m.title.visible = not m.top.preview
  if m.top.focused then name = name + "-focus"
  m.glass.uri = "pkg:/images/" + name + ".png"
  if m.wasFocused <> m.top.focused then
    m.animation.control = "stop"
    if m.top.focused then target = [1.035,1.035] else target = [1,1]
    m.interpolator.keyValue = [m.visual.scale,target]
    m.animation.control = "start"
    m.wasFocused = m.top.focused
  end if
end sub
