' RMusic para Roku: letras de LRCLIB, igual que LyricsRepository.kt (Android).

function Ly_Request(endpoint as String, params as Object) as Dynamic
    parts = []
    for each p in params
        parts.Push(p[0] + "=" + RM_Escape(p[1]))
    end for
    response = RM_Get("https://lrclib.net/api/" + endpoint + "?" + parts.Join("&"), { "User-Agent": "RMusic/1.0" }, 8000)
    if not response.ok then return invalid
    return RM_ParseJson(response.body)
end function

function Ly_Parse(text as String) as Object
    lines = []
    re = CreateObject("roRegex", "\[(\d+):(\d+)(?:\.(\d+))?\]\s*(.*)", "")
    for each raw in text.Split(Chr(10))
        m = re.Match(raw)
        if m.Count() > 4 then
            fraction = Left(m[3] + "000", 3)
            ms = (Val(m[1]) * 60 + Val(m[2])) * 1000 + Val(fraction)
            words = m[4].Replace(Chr(13), "").Trim()
            if words <> "" then lines.Push({ t: ms, text: words })
        end if
    end for
    return lines
end function

function Ly_Decode(data as Dynamic) as Object
    return { plain: RM_Str(data, ["plainLyrics"]), lines: Ly_Parse(RM_Str(data, ["syncedLyrics"])) }
end function

function Ly_Squash(text as Dynamic) as String
    return RM_Normalize(text).Replace(" ", "")
end function

' Letra de YouTube Music de la grabación que suena (videoId): con el cliente ANDROID_MUSIC viene
' sincronizada al milisegundo con ese mismo audio. { lines, plain } o invalid.
function Ly_YouTube(videoId as String) as Dynamic
    if videoId = "" then return invalid
    nextBody = FormatJson(RM_J(["context", Yt_MusicContext(), "videoId", videoId]))
    response = RM_Post("https://music.youtube.com/youtubei/v1/next?prettyPrint=false", nextBody, Yt_MusicHeaders(), 10000)
    if not response.ok then return invalid
    m1 = CreateObject("roRegex", Chr(34) + "browseId" + Chr(34) + ":" + Chr(34) + "(MPLY[^" + Chr(34) + "]+)" + Chr(34), "").Match(response.body)
    if m1.Count() < 2 then return invalid
    client = RM_J(["clientName", "ANDROID_MUSIC", "clientVersion", "7.27.52", "osName", "Android", "osVersion", "11", "androidSdkVersion", 30, "hl", "es", "gl", "US"])
    body = FormatJson(RM_J(["context", RM_J(["client", client]), "browseId", m1[1]]))
    response = RM_Post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", body, {
        "Content-Type": "application/json", "User-Agent": "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip"
    }, 12000)
    if not response.ok then return invalid
    text = response.body
    lines = []
    ' La respuesta es grande (cientos de KB): solo se lee el arreglo timedLyricsData.
    key = Chr(34) + "timedLyricsData" + Chr(34) + ":["
    start = Instr(1, text, key)
    if start > 0 then
        finish = Instr(start, text, "}}}]")
        if finish > 0 then
            data = ParseJson(Mid(text, start + Len(key) - 1, finish + 4 - (start + Len(key) - 1)))
            if RM_IsArr(data) then
                for each cue in data
                    words = RM_Str(cue, ["lyricLine"]).Trim()
                    if words <> "" and words <> "♪" then lines.Push({ t: Int(RM_Num(cue, ["cueRange", "startTimeMilliseconds"])), text: words })
                end for
            end if
        end if
    end if
    plain = ""
    if lines.Count() = 0 then
        ' Sin tiempos: el texto de la ficha de letra (cliente web).
        webBody = FormatJson(RM_J(["context", Yt_MusicContext(), "browseId", m1[1]]))
        response = RM_Post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false", webBody, Yt_MusicHeaders(), 10000)
        if response.ok then
            for each shelf in RM_Collect(RM_ParseJson(response.body), "musicDescriptionShelfRenderer", [])
                if plain = "" then
                    for each textRun in RM_Arr(shelf, ["description", "runs"])
                        plain = plain + RM_Str(textRun, ["text"])
                    end for
                end if
            end for
        end if
    end if
    if lines.Count() = 0 and plain = "" then return invalid
    return { lines: lines, plain: plain, source: "YouTube Music" }
end function

' { lines: [{t, text}], plain, message }. Primero la letra sincronizada de YouTube Music de la misma
' grabación que suena; si no hay, LRCLIB (como Android); al final, letra sin tiempos.
function Ly_Find(track as Object, videoId = "" as String) as Object
    youtube = invalid
    try
        youtube = Ly_YouTube(videoId)
    catch e
        print "RMusic letra YouTube: "; RM_ErrorText(e)
    end try
    if youtube <> invalid and youtube.lines.Count() > 0 then return youtube
    plainText = ""
    if youtube <> invalid then plainText = youtube.plain
    song = invalid
    ' Otras grabaciones de la misma canción: con la misma duración (±3 s) su letra sincronizada sirve
    ' igual; de otra duración se desfasaría, así que de esas solo se toma el texto.
    try
        song = Yt_SongData(track)
        tried = 0
        for each row in Yt_Search(song.artists + " " + song.name)
            if tried < 3 and row.videoId <> videoId and RM_Overlap(song.name, row.title) >= 0.7 and RM_Overlap(song.artists, row.artists) >= 0.5 then
                sameLength = row.duration > 0 and song.duration > 0 and Abs(row.duration - song.duration) <= 3000
                if sameLength or plainText = "" then
                    tried = tried + 1
                    other = Ly_YouTube(row.videoId)
                    if other <> invalid then
                        if sameLength and other.lines.Count() > 0 then return other
                        if plainText = "" then plainText = Ly_TextOf(other)
                    end if
                end if
            end if
        end for
    catch e
        print "RMusic letra (otras grabaciones): "; RM_ErrorText(e)
    end try
    lrclib = Ly_FindLrclib(track)
    if lrclib.lines.Count() > 0 then return lrclib
    if plainText = "" then plainText = lrclib.plain
    if plainText = "" then return lrclib
    duration = RM_Num(track, ["duration"])
    if song <> invalid then duration = song.duration
    return Ly_Estimated(plainText, duration)
end function

function Ly_TextOf(data as Object) as String
    if data.plain <> "" then return data.plain
    parts = []
    for each line in data.lines
        parts.Push(line.text)
    end for
    return parts.Join(Chr(10))
end function

' Letra sin tiempos repartida a lo largo de la canción (entre el 8 % y el 92 %), para que avance sola.
function Ly_Estimated(text as String, durationMs as Dynamic) as Object
    rows = []
    for each raw in text.Split(Chr(10))
        t = raw.Replace(Chr(13), "").Trim()
        if t <> "" then rows.Push(t)
    end for
    lines = []
    if rows.Count() > 0 and durationMs > 0 then
        first = durationMs * 0.08
        span = durationMs * 0.84
        for i = 0 to rows.Count() - 1
            lines.Push({ t: Int(first + span * i / rows.Count()), text: rows[i] })
        end for
    end if
    return { lines: lines, plain: text, estimated: true, source: "estimada" }
end function

function Ly_FindLrclib(track as Object) as Object
    title = RM_Str(track, ["name"])
    artist = RM_Str(track, ["artists"]).Split(",")[0].Trim()
    seconds = Int(RM_Num(track, ["duration"]) / 1000)
    exact = invalid
    data = Ly_Request("get", [["track_name", title], ["artist_name", artist], ["album_name", RM_Str(track, ["album"])], ["duration", seconds.ToStr()]])
    if RM_IsAA(data) then
        exact = Ly_Decode(data)
        if exact.lines.Count() > 0 then return exact
    end if
    results = Ly_Request("search", [["track_name", title], ["artist_name", artist]])
    if RM_IsArr(results) and seconds > 0 then
        best = invalid
        bestGap = 999
        for each r in results
            gap = Abs(RM_Num(r, ["duration"]) - seconds)
            if Ly_Squash(RM_Str(r, ["trackName"])) = Ly_Squash(title) and Ly_Squash(RM_Str(r, ["artistName"])) = Ly_Squash(artist) and gap <= 3 and RM_Str(r, ["syncedLyrics"]) <> "" and gap < bestGap then
                best = r
                bestGap = gap
            end if
        end for
        if best <> invalid then return Ly_Decode(best)
    end if
    if exact <> invalid and exact.plain <> "" then return exact
    return { lines: [], plain: "", message: "Letra no disponible" }
end function
