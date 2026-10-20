sub init()
  m.cover = m.top.FindNode("cover")
  m.artistMask = m.top.FindNode("artistMask")
  m.title = m.top.FindNode("title")
  m.artist = m.top.FindNode("artist")
  m.border = m.top.FindNode("border")
  m.shadow = m.top.FindNode("shadow")
  m.top.scaleRotateCenter = [108, 128]
end sub

sub showContent()
  item = m.top.itemContent
  if item = invalid then return
  m.cover.uri = item.HDPosterUrl
  m.artistMask.visible = m.top.isArtist
  m.title.text = item.title
  m.artist.text = item.description
end sub

sub showFocus()
  m.border.visible = m.top.focused
  if m.top.focused then
    m.top.scale = [1.06, 1.06]
    m.shadow.opacity = 0.75
  else
    m.top.scale = [1.0, 1.0]
    m.shadow.opacity = 0.45
  end if
end sub
