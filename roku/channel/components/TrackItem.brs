sub init()
  m.back = m.top.FindNode("back")
  m.accent = m.top.FindNode("accent")
  m.number = m.top.FindNode("number")
  m.title = m.top.FindNode("trackTitle")
  m.artist = m.top.FindNode("trackArtist")
  m.duration = m.top.FindNode("duration")
end sub

sub refresh()
  m.number.text = m.top.numberText
  m.title.text = m.top.titleText
  m.artist.text = m.top.artistText
  m.duration.text = m.top.durationText
  m.back.visible = m.top.focused
  m.accent.visible = m.top.focused
end sub
