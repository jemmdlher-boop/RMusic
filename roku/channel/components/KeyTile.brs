sub init()
  m.back = m.top.FindNode("back")
  m.caption = m.top.FindNode("caption")
end sub

sub refresh()
  m.caption.text = m.top.keyText
  if m.top.focused then
    m.back.color = "0x6d8dffff"
    m.caption.color = "0x0b0c10ff"
    m.top.scale = [1.06, 1.06]
  else
    m.back.color = "0x343d46ff"
    m.caption.color = "0xffffffff"
    m.top.scale = [1.0, 1.0]
  end if
end sub
