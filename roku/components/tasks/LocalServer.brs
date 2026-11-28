' Mini servidor HTTP dentro de la propia tele (127.0.0.1): solo entrega los manifiestos DASH que
' el canal escribe en tmp:/, porque el reproductor de Roku no abre URLs tmp:/. El audio y el video
' siguen llegando directo de YouTube a la tele; aquí no pasa nada más que el XML del manifiesto.
' También borra los archivos temporales viejos (roFileSystem no se puede usar en la interfaz).

sub init()
    m.top.functionName = "runTask"
end sub

sub runTask()
    port = CreateObject("roMessagePort")
    m.top.ObserveField("cleanup", port)
    server = invalid
    for p = 8899 to 8919
        candidate = CreateObject("roStreamSocket")
        addr = CreateObject("roSocketAddress")
        addr.SetHostName("127.0.0.1")
        addr.SetPort(p)
        candidate.SetReuseAddr(true)
        candidate.SetAddress(addr)
        candidate.SetMessagePort(port)
        if candidate.Listen(8) then
            server = candidate
            m.top.port = p
            exit for
        end if
        candidate.Close()
    end for
    if server = invalid then
        print "RMusic servidor local: no se pudo abrir ningún puerto"
        m.top.port = -1
    else
        server.NotifyReadable(true)
        print "RMusic servidor local en 127.0.0.1:"; m.top.port
    end if
    clients = {}
    while true
        msg = Wait(0, port)
        t = Type(msg)
        if t = "roSGNodeEvent" then
            Cleanup(msg.GetData())
        else if t = "roSocketEvent" and server <> invalid then
            id = msg.GetSocketID()
            if id = server.GetID() then
                if server.IsReadable() then
                    conn = server.Accept()
                    if conn <> invalid then
                        conn.SetMessagePort(port)
                        conn.NotifyReadable(true)
                        clients[conn.GetID().ToStr()] = { sock: conn, buf: "" }
                    end if
                end if
            else
                key = id.ToStr()
                c = clients.Lookup(key)
                if c <> invalid and c.sock.IsReadable() then
                    n = c.sock.GetCountRcvBuf()
                    if n <= 0 then
                        c.sock.Close()
                        clients.Delete(key)
                    else
                        c.buf = c.buf + c.sock.ReceiveStr(n)
                        if Instr(1, c.buf, Chr(13) + Chr(10) + Chr(13) + Chr(10)) > 0 or Len(c.buf) > 8192 then
                            Answer(c.sock, c.buf)
                            c.sock.Close()
                            clients.Delete(key)
                        end if
                    end if
                end if
            end if
        end if
    end while
end sub

sub Answer(sock as Object, request as String)
    re = CreateObject("roRegex", "^(GET|HEAD) /(rm[A-Za-z0-9_-]*\.mpd)[ ?]", "")
    m1 = re.Match(request)
    body = ""
    status = "404 Not Found"
    if m1.Count() > 2 then
        body = ReadAsciiFile("tmp:/" + m1[2])
        if body <> "" then status = "200 OK"
    end if
    crlf = Chr(13) + Chr(10)
    head = "HTTP/1.1 " + status + crlf + "Content-Type: application/dash+xml" + crlf
    head = head + "Content-Length: " + Len(body).ToStr() + crlf + "Cache-Control: no-store" + crlf + "Connection: close" + crlf + crlf
    data = head
    if m1.Count() > 1 and m1[1] = "GET" then data = data + body
    sent = 0
    tries = 0
    while sent < Len(data) and tries < 200
        n = sock.SendStr(Mid(data, sent + 1))
        if n > 0 then sent = sent + n
        tries = tries + 1
    end while
end sub

' Borra de tmp:/ los archivos rm_* cuyo id no está en la lista keep.
sub Cleanup(keep as Dynamic)
    if Type(keep) <> "roArray" then return
    wanted = {}
    wanted.SetModeCaseSensitive()
    for each id in keep
        wanted[id] = true
    end for
    fs = CreateObject("roFileSystem")
    for each name in fs.GetDirectoryListing("tmp:/")
        if Left(name, 3) = "rm_" then
            ' rm_<id>.mpd, rm_<id>.m4a, rm_<id>_mv<n>.mpd (videoclip)
            id = Mid(name, 4).Split(".")[0].Split("_")[0]
            if not wanted.DoesExist(id) then fs.Delete("tmp:/" + name)
        end if
    end for
end sub
