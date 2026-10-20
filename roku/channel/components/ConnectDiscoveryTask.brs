sub init()
  m.top.functionName = "discover"
end sub

sub discover()
  socket = CreateObject("roDatagramSocket")
  port = CreateObject("roMessagePort")
  socket.SetMessagePort(port)
  socket.SetReuseAddr(true)
  address = CreateObject("roSocketAddress")
  address.SetPort(8765)
  socket.SetAddress(address)
  if not socket.eOK() then
    m.top.response = { ok: false }
    return
  end if
  socket.NotifyReadable(true)
  best = invalid
  started = CreateObject("roTimespan")
  while started.TotalMilliseconds() < 4500
    event = Wait(700, port)
    if type(event) = "roSocketEvent" then
      raw = socket.ReceiveStr(4096)
      value = ParseJson(raw)
      if value <> invalid and value.service = "rmusic-connect" and Left(value.url, 7) = "http://" then
        if best = invalid or value.priority > best.priority then best = value
        if value.priority >= 100 then exit while
      end if
    end if
  end while
  socket.Close()
  if best = invalid then m.top.response = { ok: false } else m.top.response = { ok: true, device: best }
end sub
