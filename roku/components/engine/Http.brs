' RMusic para Roku: peticiones HTTPS del motor (metadatos y enlaces; el audio va en PrepareTask).

function RM_BrowserUA() as String
    return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
end function

function RM_NewTransfer(url as String, headers as Dynamic, port as Object) as Object
    xfer = CreateObject("roUrlTransfer")
    xfer.SetPort(port)
    xfer.SetUrl(url)
    xfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
    xfer.InitClientCertificates()
    xfer.RetainBodyOnError(true)
    if RM_IsAA(headers) then
        for each name in headers
            xfer.AddHeader(name, headers[name])
        end for
    end if
    return xfer
end function

' { code, ok, body, headers (arreglo de pares {nombre: valor}) }. code < 0: error de red.
function RM_Http(method as String, url as String, headers as Dynamic, body = "" as String, timeoutMs = 20000 as Integer) as Object
    result = { code: 0, ok: false, body: "", headers: [] }
    lanRe = CreateObject("roRegex", "^http://(192\.168\.|10\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)", "")
    if Left(url, 8) <> "https://" and not lanRe.IsMatch(url) then
        result.code = -1
        return result
    end if
    port = CreateObject("roMessagePort")
    xfer = RM_NewTransfer(url, headers, port)
    xfer.EnableEncodings(true)
    if method = "POST" then
        xfer.SetRequest("POST")
        started = xfer.AsyncPostFromString(body)
    else
        started = xfer.AsyncGetToString()
    end if
    if not started then
        result.code = -2
        return result
    end if
    while true
        msg = Wait(timeoutMs, port)
        if msg = invalid then
            xfer.AsyncCancel()
            result.code = -28
            return result
        end if
        if Type(msg) = "roUrlEvent" and msg.GetInt() = 1 then
            result.code = msg.GetResponseCode()
            result.body = msg.GetString()
            result.headers = msg.GetResponseHeadersArray()
            result.ok = result.code >= 200 and result.code < 300
            return result
        end if
    end while
    return result
end function

function RM_Get(url as String, headers = invalid as Dynamic, timeoutMs = 20000 as Integer) as Object
    return RM_Http("GET", url, headers, "", timeoutMs)
end function

function RM_Post(url as String, body as String, headers = invalid as Dynamic, timeoutMs = 20000 as Integer) as Object
    return RM_Http("POST", url, headers, body, timeoutMs)
end function

' Todos los valores de una cabecera de respuesta (p. ej. varias Set-Cookie).
function RM_HeaderValues(headers as Object, name as String) as Object
    out = []
    wanted = LCase(name)
    for each pair in headers
        if RM_IsAA(pair) then
            for each key in pair
                if LCase(key) = wanted then out.Push(pair[key])
            end for
        end if
    end for
    return out
end function

function RM_ParseJson(text as String) as Dynamic
    if text = "" then return invalid
    return ParseJson(text)
end function
