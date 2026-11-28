' RMusic para Roku: videoclip oficial de una canción, como MusicVideoFinder (MusicVideo.kt).
'
' Solo cuenta un video que claramente es el clip de la canción: título, artista (su canal o su
' canal VEVO, o un sello verificado que nombra al artista), una señal de "video oficial" y una
' duración compatible. Videos con letra, audio, en vivo, covers, etc. se descartan.
'
' En Roku no se pueden reproducir a la vez el nodo Audio y un nodo Video, así que el clip se arma
' como un manifiesto DASH local: imagen del clip (H.264, VISIONOS, máximo 1080p) + audio AAC de la
' grabación de la canción. El nodo Video lo reproduce todo junto, sincronizado por construcción, y
' pide cada segmento con rangos acotados (googlevideo frena las lecturas sin rango).

function Mv_Positive() as Object
    return ["official video", "official music video", "video oficial", "videoclip", "video clip", "music video", "clip officiel", "videoclipe", "(video)", "[video]", "official mv", " mv"]
end function

function Mv_Negative() as Object
    return ["lyric", "letra", "audio", "visualizer", "visualiser", "en vivo", "live", "cover", "karaoke", "reaction", "reaccion", "instrumental", "8d", "slowed", "sped up", "remix", "tutorial", "acustico", "acoustic"]
end function

function Mv_Text(value as Dynamic) as String
    if not RM_IsAA(value) then return ""
    simple = RM_Str(value, ["simpleText"])
    if simple <> "" then return simple
    out = ""
    for each textRun in RM_Arr(value, ["runs"])
        out = out + RM_Str(textRun, ["text"])
    end for
    return out
end function

function Mv_Length(text as String) as Integer
    total = 0
    parts = text.Split(":")
    if parts.Count() < 2 then return 0
    for each p in parts
        total = total * 60 + Int(RM_Val(p.Trim()))
    end for
    return total * 1000
end function

' Primer trozo antes de " (" o " - ", como en Android.
function Mv_SongTitle(title as String) as String
    t = title
    i = Instr(1, t, " (")
    if i > 0 then t = Left(t, i - 1)
    i = Instr(1, t, " - ")
    if i > 0 then t = Left(t, i - 1)
    return t
end function

function Mv_MainArtist(artists as String) as String
    a = LCase(artists)
    cut = Len(artists)
    for each sep in [",", "&", " feat", " ft.", " x "]
        i = Instr(1, a, sep)
        if i > 0 and i - 1 < cut then cut = i - 1
    end for
    return Left(artists, cut).Trim()
end function

function Mv_Score(name as String, channel as String, verified as Boolean, lengthMs as Integer, views as Dynamic, title as String, artist as String, durationMs as Dynamic) as Dynamic
    if RM_Overlap(Mv_SongTitle(title), name) < 0.7 then return invalid
    rawName = LCase(name)
    rawTitle = LCase(title)
    for each bad in Mv_Negative()
        if Instr(1, rawName, bad) > 0 and Instr(1, rawTitle, bad) = 0 then return invalid
    end for
    channelName = RM_Normalize(channel)
    if Right(channelName, 6) = " topic" or channelName = "topic" then return invalid
    vevo = Right(channelName.Replace(" ", ""), 4) = "vevo"
    artistChannel = vevo or RM_Overlap(artist, channelName) >= 0.8
    labelled = false
    for each good in Mv_Positive()
        if Instr(1, rawName, good) > 0 then labelled = true
    end for
    labelChannel = not artistChannel and verified and labelled and RM_Overlap(artist, name) >= 0.8
    if not artistChannel and not labelChannel then return invalid
    dash = Instr(1, name, " - ")
    artistDashTitle = dash > 0 and RM_Overlap(artist, Left(name, dash - 1)) >= 0.5
    if not labelled and not vevo and not artistDashTitle then return invalid
    if durationMs > 0 and lengthMs > 0 and (lengthMs < durationMs - 20000 or lengthMs > durationMs + 120000) then return invalid
    closeness = 0.5
    if durationMs > 0 and lengthMs > 0 then
        gap = Abs(lengthMs - durationMs) / 60000.0
        if gap > 1 then gap = 1
        closeness = 1.0 - gap
    end if
    score = closeness + Log(views + 1.0) / Log(10) * 0.5
    if labelled then score = score + 1.5
    if artistChannel then score = score + 1.0
    return score
end function

' Hasta tres videoclips oficiales, el mejor primero; [] si la canción no tiene uno claro.
function Mv_Find(title as String, artists as String, durationMs as Dynamic) as Object
    artist = Mv_MainArtist(artists)
    client = RM_J(["clientName", "WEB", "clientVersion", "2.20241126.01.00", "hl", "es", "gl", "US"])
    body = FormatJson(RM_J(["context", RM_J(["client", client]), "query", artist + " " + title + " video oficial", "params", "EgIQAQ=="]))
    response = RM_Post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body, {
        "Content-Type": "application/json", "Origin": "https://www.youtube.com", "User-Agent": RM_BrowserUA()
    }, 12000)
    if not response.ok then throw "La búsqueda de videoclips no respondió (HTTP " + response.code.ToStr() + ")"
    data = RM_ParseJson(response.body)
    idRe = CreateObject("roRegex", "^[A-Za-z0-9_-]{11}$", "")
    digits = CreateObject("roRegex", "[^0-9]", "")
    scored = []
    for each v in RM_Collect(data, "videoRenderer", [])
        id = RM_Str(v, ["videoId"])
        if idRe.IsMatch(id) then
            name = Mv_Text(v.Lookup("title"))
            channel = Mv_Text(v.Lookup("ownerText"))
            if channel = "" then channel = Mv_Text(v.Lookup("longBylineText"))
            lengthMs = Mv_Length(RM_Str(v, ["lengthText", "simpleText"]))
            viewText = digits.ReplaceAll(Mv_Text(v.Lookup("viewCountText")), "")
            views = 0.0
            if viewText <> "" then views = Val(viewText)
            verified = Instr(1, FormatJson(RM_Arr(v, ["ownerBadges"])), "BADGE_STYLE_TYPE_VERIFIED") > 0
            score = Mv_Score(name, channel, verified, lengthMs, views, title, artist, durationMs)
            if score <> invalid then scored.Push({ id: id, score: score })
        end if
    end for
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

function Mv_Ranged(formats as Object, itag as Integer) as Dynamic
    for each f in formats
        if Int(RM_Num(f, ["itag"])) = itag and RM_IsAA(f.indexRange) and RM_IsAA(f.initRange) then return f
    end for
    return invalid
end function

' Manifiesto DASH local con el videoclip y el audio de la canción.
' track: la canción; recordingId: la grabación de YouTube Music que ya suena; path: dónde escribirlo.
' Devuelve { ok, url, ua, clipId, itag } o { ok: false, reason }.
function Mv_Prepare(track as Object, recordingId as String, path as String, videoOnly = false as Boolean) as Object
    song = Yt_SongData(track)
    clips = Mv_Find(song.name, song.artists, song.duration)
    if clips.Count() = 0 then return { ok: false, reason: "none" }
    vision = Yt_Clients()[0]
    audio = invalid
    if not videoOnly then
        if recordingId = "" then recordingId = Yt_Recordings(track, false)[0]
        songFormats = Yt_DirectFormats(recordingId, vision)
        if songFormats = invalid then return { ok: false, reason: "audio" }
        audio = Mv_Ranged(songFormats.formats, 140)
        if audio = invalid then return { ok: false, reason: "audio" }
        if RM_Str(track, ["source"]) = "file" and song.duration > 0 then
            ' Canción del teléfono: el clip suena con el audio de YouTube, así que tiene que ser la
            ' misma versión que el archivo.
            gap = Abs(RM_Num(audio, ["approxDurationMs"]) - song.duration)
            if gap > 3000 then return { ok: false, reason: "duration" }
        end if
    end if
    ' Máximo 1080p (4K saturaba la red en el celular); 720p en teles HD.
    wanted = [137, 136, 135]
    di = CreateObject("roDeviceInfo")
    mode = LCase(di.GetVideoMode())
    if di.GetDisplaySize().h < 1000 and Left(mode, 4) <> "1080" and Instr(1, mode, "2160") = 0 and Instr(1, mode, "4k") = 0 then wanted = [136, 135]
    for each clipId in clips
        found = Yt_DirectFormats(clipId, vision)
        if found <> invalid then
            for each itag in wanted
                video = Mv_Ranged(found.formats, itag)
                if video <> invalid then
                    seconds = 0
                    if audio <> invalid then seconds = RM_Num(audio, ["approxDurationMs"]) / 1000.0
                    if seconds <= 0 then seconds = RM_Num(video, ["approxDurationMs"]) / 1000.0
                    if seconds <= 0 then seconds = song.duration / 1000.0
                    if audio = invalid then
                        WriteAsciiFile(path, Yt_VideoMpd(seconds, video))
                    else
                        WriteAsciiFile(path, Yt_Mpd(seconds, video, audio))
                    end if
                    width = RM_Num(video, ["width"])
                    height = RM_Num(video, ["height"])
                    ' Franjas de cine dentro del cuadro (solo en cuadros 16:9, como las capturas).
                    bars = { top: 0, bottom: 0 }
                    if height > 0 and width / height > 1.7 then
                        try
                            found = Lb_ForVideo(clipId)
                            if found <> invalid and found.top <= 0.2 and found.bottom <= 0.2 then bars = found
                        catch e
                            print "RMusic franjas: "; RM_ErrorText(e)
                        end try
                    end if
                    return { ok: true, url: path, ua: vision.ua, clipId: clipId, itag: itag, width: width, height: height, barTop: bars.top, barBottom: bars.bottom, recordingId: recordingId }
                end if
            end for
        end if
    end for
    return { ok: false, reason: "formats" }
end function
