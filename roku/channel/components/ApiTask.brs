sub init()
    m.top.functionName = "runTask"
end sub

sub runTask()
    transfer = CreateObject("roUrlTransfer")
    transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
    transfer.InitClientCertificates()
    port = CreateObject("roMessagePort")
    transfer.SetMessagePort(port)
    url = m.top.endpoint
    if m.top.queryName <> "" then url = url + "?" + m.top.queryName + "=" + transfer.Escape(m.top.queryValue)
    transfer.SetUrl(url)
    if m.top.authorization <> "" then transfer.AddHeader("Authorization", "Bearer " + m.top.authorization)
    transfer.RetainBodyOnError(true)
    started = false
    if m.top.method = "PUT" or m.top.method = "POST" then
        transfer.SetRequest(m.top.method)
        transfer.AddHeader("Content-Type", "application/json")
        started = transfer.AsyncPostFromString(m.top.body)
    else
        started = transfer.AsyncGetToString()
    end if
    if not started then
        m.top.response = { ok: false, tag: m.top.tag, error: "No se pudo iniciar la solicitud." }
        return
    end if
    event = Wait(70000, port)
    if type(event) <> "roUrlEvent" then
        m.top.response = { ok: false, tag: m.top.tag, error: "El servicio tardo demasiado." }
        return
    end if
    body = event.GetString()
    code = event.GetResponseCode()
    result = invalid
    if body <> invalid and Len(body) > 0 then result = ParseJson(body)
    if code < 200 or code >= 300 or result = invalid then
        message = "Servicio HTTP " + code.ToStr()
        if code < 0 then
            message = "Sin acceso al servicio (" + code.ToStr() + "): " + event.GetFailureReason()
        end if
        if result <> invalid and result.error <> invalid then message = result.error
        m.top.response = { ok: false, tag: m.top.tag, error: message, status: code }
    else
        m.top.response = { ok: true, tag: m.top.tag, data: result }
    end if
end sub
