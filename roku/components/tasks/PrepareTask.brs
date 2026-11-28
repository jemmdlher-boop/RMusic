' Prepara el audio de una canción. request: { track, skip, mode ("bloques" | "directo"), token }.
' result: { ok, token, id, kind ("file" | "url"), url, ua, itag, videoId, skip, error }.

sub init()
    m.top.functionName = "runTask"
end sub

sub runTask()
    req = m.top.request
    track = req.track
    skip = Int(RM_Num(req, ["skip"]))
    res = { ok: false, token: req.token, id: RM_Str(track, ["id"]), skip: skip }
    try
        link = Yt_Resolve(track, skip)
        res.videoId = link.videoId
        res.itag = link.itag
        res.ua = link.ua
        mode = RM_Str(req, ["mode"])
        mpd = ""
        if mode = "dash" then mpd = Yt_AudioMpd(link.format, RM_Num(track, ["duration"]) / 1000.0)
        if mpd <> "" then
            ' Segmentos DASH (lo que el reproductor de Roku sí acepta del AAC de YouTube).
            res.kind = "dash"
            res.url = "tmp:/rm_" + res.id + ".mpd"
            WriteAsciiFile(res.url, mpd)
            res.ok = true
        else if mode = "dash" or mode = "directo" or mode = "url" then
            res.kind = "url"
            res.url = link.url
            res.ok = true
        else
            ext = ".m4a"
            if link.itag = 18 then ext = ".mp4"
            path = "tmp:/rm_" + res.id + ext
            if Fetch(link, path) then
                res.kind = "file"
                res.url = path
                res.ok = true
            else if m.top.cancel then
                res.error = "cancelado"
            end if
        end if
    catch e
        res.error = RM_ErrorText(e)
        print "RMusic PrepareTask: "; res.error
    end try
    m.top.result = res
end sub

' Descarga el archivo en rangos de 1 MB. Un rango rechazado (403/410) renueva el enlace una vez.
function Fetch(first as Object, path as String) as Boolean
    link = first
    renewed = false
    total = link.length
    offset = 0
    block = 1048576
    chunk = path + ".part"
    fs = CreateObject("roFileSystem")
    fs.Delete(path)
    port = CreateObject("roMessagePort")
    failures = 0
    while total <= 0 or offset < total
        if m.top.cancel then
            fs.Delete(path)
            return false
        end if
        lastByte = offset + block - 1
        if total > 0 and lastByte > total - 1 then lastByte = total - 1
        fs.Delete(chunk)
        xfer = RM_NewTransfer(link.url, { "User-Agent": link.ua, "Range": "bytes=" + RM_NumStr(offset) + "-" + RM_NumStr(lastByte) }, port)
        if not xfer.AsyncGetToFile(chunk) then throw "No se pudo escribir en la memoria temporal"
        msg = invalid
        while msg = invalid
            msg = Wait(30000, port)
            if msg = invalid then exit while
            if Type(msg) <> "roUrlEvent" or msg.GetInt() <> 1 then msg = invalid
        end while
        code = -28
        headers = []
        if msg <> invalid then
            code = msg.GetResponseCode()
            headers = msg.GetResponseHeadersArray()
        else
            xfer.AsyncCancel()
        end if
        if code = 403 or code = 410 then
            if renewed then throw "YouTube rechazó el enlace (HTTP " + code.ToStr() + ")"
            renewed = true
            fresh = Yt_Renew(link)
            if fresh = invalid then throw "No se pudo renovar el enlace"
            if fresh.length > 0 and total > 0 and fresh.length <> total then throw "El archivo cambió al renovar el enlace"
            link = fresh
        else if code <> 206 and code <> 200 then
            ' Un corte de red se reintenta dos veces antes de rendirse.
            failures = failures + 1
            if failures > 2 then throw "YouTube respondió HTTP " + code.ToStr()
        else
            if total <= 0 then
                ranges = RM_HeaderValues(headers, "Content-Range")
                if ranges.Count() > 0 then
                    sizes = ranges[0].Split("/")
                    total = RM_Val(sizes[sizes.Count() - 1])
                end if
            end if
            if code = 200 then offset = 0
            data = CreateObject("roByteArray")
            data.ReadFile(chunk)
            count = data.Count()
            if count = 0 then throw "YouTube cortó la transferencia"
            if offset = 0 then
                ok = data.WriteFile(path)
            else
                ok = data.AppendFile(path)
            end if
            if not ok then throw "No hay espacio en la memoria temporal de la tele"
            offset = offset + count
            renewed = false
            failures = 0
            if total > 0 then m.top.progress = offset / total
            if code = 200 or (total <= 0 and count < block) then exit while
        end if
    end while
    fs.Delete(chunk)
    return offset > 0
end function
