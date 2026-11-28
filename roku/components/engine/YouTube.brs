' RMusic para Roku: busca la grabación de YouTube Music de una canción de Spotify y obtiene un
' enlace directo de audio. Port de YouTubeMusic.kt y MusicEngine.resolveStream (Android).
'
' Verificado contra googlevideo (2026-11): ANDROID_VR e IOS solo sirven el primer MB (403 después).
' VISIONOS (versión 0.1, X-YouTube-Client-Name 101) con visitorData entrega AAC (itag 140) sin `n`
' ni cifrado y acepta rangos en todo el archivo; ANDROID 20.10.38 itag 18 (MP4 con video) es el
' respaldo. En Roku se prefiere AAC: el nodo Audio lo reproduce directamente.

function Yt_MusicVersion() as String
    return "1.20240801.01.00"
end function

function Yt_Clients() as Object
    return [
        {
            name: "visionos", header: "101", version: "0.1",
            ua: "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
            context: RM_J(["clientName", "VISIONOS", "clientVersion", "0.1", "osName", "visionOS", "osVersion", "1.3.21O771", "deviceMake", "Apple", "deviceModel", "RealityDevice14,1"]),
            itags: [140, 139]
        }
        {
            name: "android", header: "3", version: "20.10.38",
            ua: "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip",
            context: RM_J(["clientName", "ANDROID", "clientVersion", "20.10.38", "osName", "Android", "osVersion", "11"]),
            itags: [18]
        }
    ]
end function

function Yt_MusicContext() as Object
    return RM_J(["client", RM_J(["clientName", "WEB_REMIX", "clientVersion", Yt_MusicVersion(), "hl", "en", "gl", "US"])])
end function

function Yt_MusicHeaders() as Object
    return {
        "Content-Type": "application/json", "User-Agent": RM_BrowserUA(), "Origin": "https://music.youtube.com",
        "X-YouTube-Client-Name": "67", "X-YouTube-Client-Version": Yt_MusicVersion()
    }
end function

' ---------------------------------------------------------------- visitorData

function Yt_RememberVisitor(value as String) as Void
    RM_RegWrite("yt_visitor", value + "|" + RM_Now().ToStr())
end function

function Yt_Visitor(refresh = false as Boolean) as String
    if not refresh then
        parts = RM_RegRead("yt_visitor").Split("|")
        if parts.Count() = 2 and parts[0] <> "" and RM_Now() - RM_Val(parts[1]) < 3 * 24 * 3600 then return parts[0]
    end if
    response = RM_Post("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false", FormatJson(RM_J(["context", Yt_MusicContext()])), Yt_MusicHeaders())
    value = ""
    if response.ok then value = RM_Unescape(RM_Str(RM_ParseJson(response.body), ["responseContext", "visitorData"]))
    if value = "" then throw "YouTube no entregó un identificador de visitante (HTTP " + response.code.ToStr() + ")"
    Yt_RememberVisitor(value)
    return value
end function

' ---------------------------------------------------------------- búsqueda y coincidencia

function Yt_Search(query as String) as Object
    body = FormatJson(RM_J(["context", Yt_MusicContext(), "query", query, "params", "EgWKAQIIAQ=="]))
    response = RM_Post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", body, Yt_MusicHeaders())
    if not response.ok then throw "YouTube Music no respondió a la búsqueda (HTTP " + response.code.ToStr() + ")"
    data = RM_ParseJson(response.body)
    ' La búsqueda también entrega un visitorData: la primera canción no necesita otra petición.
    if RM_RegRead("yt_visitor") = "" then
        v = RM_Unescape(RM_Str(data, ["responseContext", "visitorData"]))
        if v <> "" then Yt_RememberVisitor(v)
    end if
    rows = []
    for each item in RM_Collect(data, "musicResponsiveListItemRenderer", [])
        row = Yt_Row(item)
        if row <> invalid then rows.Push(row)
    end for
    return rows
end function

function Yt_Row(item as Object) as Dynamic
    videoId = RM_Str(item, ["playlistItemData", "videoId"])
    if videoId = "" then videoId = RM_Str(item, ["overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId"])
    if not CreateObject("roRegex", "^[A-Za-z0-9_-]{11}$", "").IsMatch(videoId) then return invalid
    columns = []
    for each col in RM_Arr(item, ["flexColumns"])
        columns.Push(RM_Arr(col, ["musicResponsiveListItemFlexColumnRenderer", "text", "runs"]))
    end for
    title = ""
    if columns.Count() > 0 then
        for each textRun in columns[0]
            title = title + RM_Str(textRun, ["text"])
        end for
    end if
    details = []
    if columns.Count() > 1 then details = columns[1]
    linked = []
    for each textRun in details
        page = RM_Str(textRun, ["navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType"])
        if page = "MUSIC_PAGE_TYPE_ARTIST" then linked.Push(RM_Str(textRun, ["text"]))
    end for
    if linked.Count() = 0 and details.Count() > 0 then linked.Push(RM_Str(details[0], ["text"]))
    duration = 0
    clockRe = CreateObject("roRegex", "^\d+(:\d{2}){1,2}$", "")
    for each textRun in details
        t = RM_Str(textRun, ["text"]).Trim()
        if clockRe.IsMatch(t) then
            duration = 0
            for each part in t.Split(":")
                duration = duration * 60 + RM_Val(part)
            end for
            duration = duration * 1000
        end if
    end for
    if title = "" then return invalid
    return { videoId: videoId, title: title, artists: linked.Join(", "), duration: duration }
end function

' Hasta tres grabaciones con el mismo título, artista y duración, la mejor primero.
function Yt_Matches(title as String, artists as String, durationMs as Dynamic, rows as Object) as Object
    tolerance = durationMs * 0.08
    if tolerance < 15000 then tolerance = 15000
    scored = []
    for each row in rows
        t = RM_Overlap(title, row.title)
        a = RM_Overlap(artists, row.artists)
        lengthOk = row.duration <= 0 or durationMs <= 0 or Abs(row.duration - durationMs) < tolerance
        if t >= 0.7 and a >= 0.5 and lengthOk then
            d = row.duration
            if d <= 0 then d = durationMs
            penalty = Abs(d - durationMs) / 15000.0
            if penalty > 1 then penalty = 1
            scored.Push({ id: row.videoId, score: t * 3 + a - penalty })
        end if
    end for
    ' Orden por puntuación (inserción: son pocas filas).
    for i = 1 to scored.Count() - 1
        j = i
        while j > 0 and scored[j - 1].score < scored[j].score
            tmp = scored[j - 1]
            scored[j - 1] = scored[j]
            scored[j] = tmp
            j = j - 1
        end while
    end for
    out = []
    for each s in scored
        if out.Count() < 3 and not RM_Contains(out, s.id) then out.Push(s.id)
    end for
    return out
end function

' Caché de coincidencias en el registro: { spotifyId: "vid1,vid2|segundos" }, con tope.
function Yt_MatchCache() as Object
    data = RM_RegReadJson("yt_matches")
    if not RM_IsAA(data) then data = {}
    data.SetModeCaseSensitive()
    return data
end function

function Yt_SavedMatch(spotifyId as String) as Object
    raw = Yt_MatchCache().Lookup(spotifyId)
    if not RM_IsStr(raw) then return []
    parts = raw.Split("|")
    if parts.Count() < 2 or RM_Now() - RM_Val(parts[1]) > 30 * 24 * 3600 then return []
    out = []
    re = CreateObject("roRegex", "^[A-Za-z0-9_-]{11}$", "")
    for each v in parts[0].Split(",")
        if re.IsMatch(v) then out.Push(v)
    end for
    return out
end function

function Yt_RememberMatch(spotifyId as String, videos as Object) as Void
    if spotifyId = "" or videos.Count() = 0 then return
    cache = Yt_MatchCache()
    keep = []
    for each v in videos
        if keep.Count() < 2 then keep.Push(v)
    end for
    cache[spotifyId] = keep.Join(",") + "|" + RM_Now().ToStr()
    if cache.Count() > 70 then
        ' Quita las más antiguas.
        oldestKey = ""
        while cache.Count() > 60
            oldest = 2147483647
            for each k in cache
                t = RM_Val(cache[k].Split("|")[1])
                if t < oldest then
                    oldest = t
                    oldestKey = k
                end if
            end for
            cache.Delete(oldestKey)
        end while
    end if
    RM_RegWrite("yt_matches", FormatJson(cache))
end function

' ---------------------------------------------------------------- enlaces

function Yt_Player(videoId as String, client as Object, visitor as String) as Object
    ctx = RM_J([])
    for each k in client.context
        ctx.AddReplace(k, client.context[k])
    end for
    ctx.AddReplace("hl", "en")
    ctx.AddReplace("gl", "US")
    ctx.AddReplace("visitorData", visitor)
    body = RM_J(["context", RM_J(["client", ctx]), "videoId", videoId, "contentCheckOk", true, "racyCheckOk", true])
    response = RM_Post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", FormatJson(body), {
        "Content-Type": "application/json", "User-Agent": client.ua, "Origin": "https://www.youtube.com",
        "X-YouTube-Client-Name": client.header, "X-YouTube-Client-Version": client.version, "X-Goog-Visitor-Id": visitor
    })
    if not response.ok then throw "YouTube respondió HTTP " + response.code.ToStr() + " (" + client.name + ")"
    data = RM_ParseJson(response.body)
    if not RM_IsAA(data) then throw "Respuesta de YouTube no válida"
    return data
end function

' Formatos con enlace directo (sin cifrado ni reto `n`), o invalid si el video no se puede reproducir.
function Yt_DirectFormats(videoId as String, client as Object) as Dynamic
    data = Yt_Player(videoId, client, Yt_Visitor())
    status = RM_Str(data, ["playabilityStatus", "status"])
    if status <> "OK" then
        ' Un visitorData rechazado se cambia una vez por el que YouTube acaba de asignar.
        fresh = RM_Unescape(RM_Str(data, ["responseContext", "visitorData"]))
        print "RMusic YouTube: "; client.name; " "; status; " "; RM_Str(data, ["playabilityStatus", "reason"])
        if fresh = "" then return invalid
        Yt_RememberVisitor(fresh)
        data = Yt_Player(videoId, client, fresh)
        if RM_Str(data, ["playabilityStatus", "status"]) <> "OK" then return invalid
    end if
    nRe = CreateObject("roRegex", "[?&]n=", "")
    out = []
    all = []
    all.Append(RM_Arr(data, ["streamingData", "adaptiveFormats"]))
    all.Append(RM_Arr(data, ["streamingData", "formats"]))
    for each f in all
        url = RM_Str(f, ["url"])
        if Left(url, 8) = "https://" and not nRe.IsMatch(url) then out.Push(f)
    end for
    return { formats: out, duration: RM_Num(data, ["videoDetails", "lengthSeconds"]) }
end function

function Yt_LinkFrom(videoId as String, client as Object, format as Object) as Object
    return {
        videoId: videoId, client: client.name, url: RM_Str(format, ["url"]), ua: client.ua,
        itag: Int(RM_Num(format, ["itag"])), mime: RM_Str(format, ["mimeType"]),
        length: RM_Num(format, ["contentLength"]), format: format
    }
end function

' Enlace directo de audio de videoId con el cliente dado, o invalid.
function Yt_Link(videoId as String, client as Object) as Dynamic
    found = Yt_DirectFormats(videoId, client)
    if found = invalid then return invalid
    for each itag in client.itags
        for each f in found.formats
            if Int(RM_Num(f, ["itag"])) = itag then return Yt_LinkFrom(videoId, client, f)
        end for
    end for
    return invalid
end function

' ---------------------------------------------------------------- canción → audio

function Yt_SongData(track as Object) as Object
    name = RM_Str(track, ["name"])
    artists = RM_Str(track, ["artists"])
    duration = RM_Num(track, ["duration"])
    if (name = "" or artists = "") and Len(RM_Str(track, ["id"])) = 22 then
        info = Sp_TrackInfo(track.id)
        if info <> invalid then
            name = info.name
            artists = info.artists
            duration = info.duration
        end if
    end if
    if name = "" then throw "La canción no tiene título"
    return { name: name, artists: artists, duration: duration }
end function

' Grabaciones de la canción en YouTube Music: la coincidencia recordada o una búsqueda nueva.
function Yt_Recordings(track as Object, fresh as Boolean) as Object
    id = RM_Str(track, ["id"])
    if not fresh then
        saved = Yt_SavedMatch(id)
        if saved.Count() > 0 then return saved
    end if
    song = Yt_SongData(track)
    rows = Yt_Search(song.artists + " " + song.name)
    found = Yt_Matches(song.name, song.artists, song.duration, rows)
    if found.Count() = 0 then throw "No hay una coincidencia fiable en YouTube Music"
    Yt_RememberMatch(id, found)
    return found
end function

function Yt_Candidates(videos as Object) as Object
    out = []
    for each v in videos
        for each c in Yt_Clients()
            if out.Count() < 3 then out.Push({ video: v, client: c })
        end for
    end for
    return out
end function

' Enlace directo de audio. skip = cuántos candidatos usables ya falló el reproductor.
' Devuelve el enlace con `candidate` (para renovarlo después con Yt_Renew).
function Yt_Resolve(track as Object, skip = 0 as Integer) as Object
    id = RM_Str(track, ["id"])
    videos = Yt_Recordings(track, false)
    lastError = ""
    for round = 0 to 1
        list = Yt_Candidates(videos)
        usable = 0
        for index = 0 to list.Count() - 1
            cand = list[index]
            link = invalid
            try
                link = Yt_Link(cand.video, cand.client)
            catch e
                lastError = RM_ErrorText(e)
            end try
            if link <> invalid then
                if usable >= skip then
                    if cand.video <> videos[0] then
                        ordered = [cand.video]
                        for each v in videos
                            if v <> cand.video then ordered.Push(v)
                        end for
                        Yt_RememberMatch(id, ordered)
                    end if
                    print "RMusic audio: "; link.client; " itag="; link.itag; " video="; link.videoId; " candidato="; index
                    link.candidate = index
                    return link
                end if
                usable = usable + 1
            end if
        end for
        ' Una coincidencia recordada que ya no suena se busca de nuevo, una vez.
        if round = 0 then
            fresh = invalid
            try
                fresh = Yt_Recordings(track, true)
            catch e
                lastError = RM_ErrorText(e)
            end try
            if fresh = invalid or fresh.Join(",") = videos.Join(",") then exit for
            videos = fresh
        end if
    end for
    message = "YouTube no entregó audio para esta canción"
    if lastError <> "" then message = message + " (" + lastError + ")"
    throw message
end function

' Enlace nuevo del mismo archivo (mismo video y cliente) cuando el anterior caducó.
function Yt_Renew(link as Object) as Dynamic
    for each c in Yt_Clients()
        if c.name = link.client then return Yt_Link(link.videoId, c)
    end for
    return invalid
end function

' ---------------------------------------------------------------- videoclip

function Yt_XmlEscape(text as String) as String
    return text.Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;").Replace(Chr(34), "&quot;")
end function

function Yt_Codecs(mime as String) as String
    re = CreateObject("roRegex", "codecs=" + Chr(34) + "([^" + Chr(34) + "]+)" + Chr(34), "")
    m = re.Match(mime)
    if m.Count() > 1 then return m[1]
    return ""
end function

function Yt_Representation(f as Object, kind as String) as String
    q = Chr(34)
    itag = RM_NumStr(RM_Num(f, ["itag"]))
    attrs = "id=" + q + itag + q + " codecs=" + q + Yt_Codecs(RM_Str(f, ["mimeType"])) + q + " bandwidth=" + q + RM_NumStr(RM_Num(f, ["bitrate"])) + q
    if kind = "video" then
        attrs = attrs + " width=" + q + RM_NumStr(RM_Num(f, ["width"])) + q + " height=" + q + RM_NumStr(RM_Num(f, ["height"])) + q
        if RM_Num(f, ["fps"]) > 0 then attrs = attrs + " frameRate=" + q + RM_NumStr(RM_Num(f, ["fps"])) + q
    else
        attrs = attrs + " audioSamplingRate=" + q + RM_Str(f, ["audioSampleRate"]) + q
    end if
    out = "<Representation " + attrs + ">"
    if kind = "audio" then out = out + "<AudioChannelConfiguration schemeIdUri=" + q + "urn:mpeg:dash:23003:3:audio_channel_configuration:2011" + q + " value=" + q + "2" + q + "/>"
    out = out + "<BaseURL>" + Yt_XmlEscape(RM_Str(f, ["url"])) + "</BaseURL>"
    out = out + "<SegmentBase indexRange=" + q + RM_Str(f, ["indexRange", "start"]) + "-" + RM_Str(f, ["indexRange", "end"]) + q + ">"
    out = out + "<Initialization range=" + q + RM_Str(f, ["initRange", "start"]) + "-" + RM_Str(f, ["initRange", "end"]) + q + "/></SegmentBase>"
    return out + "</Representation>"
end function

function Yt_Mpd(seconds as Dynamic, video as Object, audio as Object) as String
    q = Chr(34)
    duration = "PT" + RM_NumStr(Int(seconds * 10) / 10.0) + "S"
    xml = "<?xml version=" + q + "1.0" + q + " encoding=" + q + "UTF-8" + q + "?>"
    xml = xml + "<MPD xmlns=" + q + "urn:mpeg:dash:schema:mpd:2011" + q + " profiles=" + q + "urn:mpeg:dash:profile:isoff-on-demand:2011" + q
    xml = xml + " type=" + q + "static" + q + " minBufferTime=" + q + "PT2S" + q + " mediaPresentationDuration=" + q + duration + q + "><Period>"
    xml = xml + "<AdaptationSet mimeType=" + q + "video/mp4" + q + " segmentAlignment=" + q + "true" + q + " startWithSAP=" + q + "1" + q + ">" + Yt_Representation(video, "video") + "</AdaptationSet>"
    xml = xml + "<AdaptationSet mimeType=" + q + "audio/mp4" + q + " lang=" + q + "und" + q + " segmentAlignment=" + q + "true" + q + " startWithSAP=" + q + "1" + q + ">" + Yt_Representation(audio, "audio") + "</AdaptationSet>"
    return xml + "</Period></MPD>"
end function

' Manifiesto DASH solo de audio: el nodo Audio de Roku no acepta el MP4 fragmentado de YouTube
' (itag 140 es "ftypdash"), pero el reproductor de video sí lo reproduce como DASH, pidiendo cada
' segmento con un rango acotado. Devuelve "" si el formato no trae los rangos del índice.
function Yt_AudioMpd(format as Object, fallbackSeconds as Dynamic) as String
    if not RM_IsAA(format.indexRange) or not RM_IsAA(format.initRange) then return ""
    q = Chr(34)
    seconds = RM_Num(format, ["approxDurationMs"]) / 1000.0
    if seconds <= 0 then seconds = fallbackSeconds
    duration = "PT" + RM_NumStr(Int(seconds * 10) / 10.0) + "S"
    xml = "<?xml version=" + q + "1.0" + q + " encoding=" + q + "UTF-8" + q + "?>"
    xml = xml + "<MPD xmlns=" + q + "urn:mpeg:dash:schema:mpd:2011" + q + " profiles=" + q + "urn:mpeg:dash:profile:isoff-on-demand:2011" + q
    xml = xml + " type=" + q + "static" + q + " minBufferTime=" + q + "PT2S" + q + " mediaPresentationDuration=" + q + duration + q + "><Period>"
    xml = xml + "<AdaptationSet mimeType=" + q + "audio/mp4" + q + " lang=" + q + "und" + q + " segmentAlignment=" + q + "true" + q + " startWithSAP=" + q + "1" + q + ">" + Yt_Representation(format, "audio") + "</AdaptationSet>"
    return xml + "</Period></MPD>"
end function

' Manifiesto DASH solo con la imagen del videoclip (sin audio): para mostrarlo mudo mientras suena
' una canción del teléfono por el nodo Audio.
function Yt_VideoMpd(seconds as Dynamic, video as Object) as String
    q = Chr(34)
    duration = "PT" + RM_NumStr(Int(seconds * 10) / 10.0) + "S"
    xml = "<?xml version=" + q + "1.0" + q + " encoding=" + q + "UTF-8" + q + "?>"
    xml = xml + "<MPD xmlns=" + q + "urn:mpeg:dash:schema:mpd:2011" + q + " profiles=" + q + "urn:mpeg:dash:profile:isoff-on-demand:2011" + q
    xml = xml + " type=" + q + "static" + q + " minBufferTime=" + q + "PT2S" + q + " mediaPresentationDuration=" + q + duration + q + "><Period>"
    xml = xml + "<AdaptationSet mimeType=" + q + "video/mp4" + q + " segmentAlignment=" + q + "true" + q + " startWithSAP=" + q + "1" + q + ">" + Yt_Representation(video, "video") + "</AdaptationSet>"
    return xml + "</Period></MPD>"
end function
