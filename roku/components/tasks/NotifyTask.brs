' Bucle de avisos: cada valor de `post` ({ url, body }) se manda una vez; si falla, se sigue igual.

sub init()
    m.top.functionName = "runTask"
end sub

sub runTask()
    port = CreateObject("roMessagePort")
    m.top.ObserveField("post", port)
    while true
        msg = Wait(0, port)
        if Type(msg) = "roSGNodeEvent" then
            data = msg.GetData()
            if Type(data) = "roAssociativeArray" and data.url <> invalid then Send(data.url, data.body)
        end if
    end while
end sub

sub Send(url as String, body as String)
    xfer = CreateObject("roUrlTransfer")
    reply = CreateObject("roMessagePort")
    xfer.SetPort(reply)
    xfer.SetUrl(url)
    xfer.AddHeader("Content-Type", "application/json")
    xfer.SetRequest("POST")
    if xfer.AsyncPostFromString(body) then
        msg = Wait(3000, reply)
        if msg = invalid then xfer.AsyncCancel()
    end if
end sub
