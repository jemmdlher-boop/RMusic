sub init()
  m.top.functionName = "loadLyrics"
end sub

sub loadLyrics()
  transfer = CreateObject("roUrlTransfer")
  port = CreateObject("roMessagePort")
  transfer.SetMessagePort(port)
  transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
  transfer.InitClientCertificates()
  transfer.AddHeader("User-Agent", "RMusic-Roku/1.0")
  url = "https://lrclib.net/api/get?track_name=" + transfer.Escape(m.top.trackTitle) + "&artist_name=" + transfer.Escape(m.top.artist)
  if m.top.duration > 0 then url = url + "&duration=" + Int(m.top.duration + 0.5).ToStr()
  transfer.SetUrl(url)
  if transfer.AsyncGetToString() then
    event = Wait(6500, port)
    if type(event) = "roUrlEvent" then
      if event.GetResponseCode() = 200 then
        data = ParseJson(event.GetString())
        if data <> invalid then
          lines = []
          plain = ""
          if data.syncedLyrics <> invalid then lines = parseNativeLrc(data.syncedLyrics)
          if data.plainLyrics <> invalid then plain = data.plainLyrics
          m.top.response = { ok: true, tag: m.top.tag, data: { lines: lines, synced: lines.Count() > 0, plain: plain } }
          return
        end if
      end if
    end if
  end if
  transfer.AsyncCancel()
  m.top.response = { ok: false, tag: m.top.tag, error: "No hay letra directa disponible." }
end sub

function parseNativeLrc(text as String) as Object
  lines = []
  offset = 0.0
  offsetPattern = CreateObject("roRegex", "\[offset:([+-]?[0-9]+)\]", "i")
  match = offsetPattern.Match(text)
  if match.Count() > 1 then offset = Val(match[1]) / 1000.0
  stamps = CreateObject("roRegex", "\[([0-9]+):([0-9]{2})([.:][0-9]+)?\]", "")
  tags = CreateObject("roRegex", "\[[^\]]*\]|<[0-9]+:[0-9]+([.][0-9]+)?>", "")
  for each raw in text.Split(Chr(10))
    words = tags.ReplaceAll(raw, "").Trim()
    remaining = raw
    match = stamps.Match(remaining)
    while match.Count() > 2
      seconds = Val(match[1]) * 60 + Val(match[2]) + offset
      if match.Count() > 3 then
        if Len(match[3]) > 1 then seconds = seconds + Val("0." + Mid(match[3], 2))
      end if
      if seconds < 0 then seconds = 0
      lines.Push({ time: seconds, text: words })
      start = Instr(1, remaining, match[0])
      remaining = Mid(remaining, start + Len(match[0]))
      match = stamps.Match(remaining)
    end while
  end for
  lines.SortBy("time")
  return lines
end function
