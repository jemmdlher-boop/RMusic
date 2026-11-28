' RMusic para Roku: catálogo de Spotify con la sesión anónima del reproductor web (open.spotify.com).
' Port directo de SpotifyWeb.kt (Android): misma página, mismo TOTP v61, mismo clienttoken y las
' mismas consultas GraphQL persistidas (pathfinder/v2/query). Sin cuenta y sin servidores propios.

function Sp_Hash(op as String) as String
    hashes = {
        searchDesktop: "fcad5a3e0d5af727fb76966f06971c19cfa2275e6ff7671196753e008611873c"
        home: "3a67ee0ea6abad2ebad2e588a9aa130fc98d6b553f5b05ac6467503d02133bdc"
        getAlbum: "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10"
        getTrack: "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294"
        queryArtistOverview: "446130b4a0aa6522a686aafccddb0ae849165b5e0436fd802f96e0243617b5d8"
        queryArtistDiscographyAll: "5e07d323febb57b4a56a42abbf781490e58764aa45feb6e3dc0591564fc56599"
        fetchPlaylist: "bb67e0af06e8d6f52b531f97468ee4acd44cd0f82b988e15c2ea47b1148efc77"
    }
    return hashes[op]
end function

' Idioma de la tele, p. ej. "es-MX,es;q=0.9,en;q=0.5".
function Sp_AcceptLanguage() as String
    locale = CreateObject("roDeviceInfo").GetCurrentLocale()
    if not RM_IsStr(locale) or locale = "" then return "es-MX,es;q=0.9,en;q=0.5"
    tag = locale.Replace("_", "-")
    lang = tag.Split("-")[0]
    return tag + "," + lang + ";q=0.9,en;q=0.5"
end function

function Sp_TimeZone() as String
    tz = CreateObject("roDeviceInfo").GetTimeZone()
    if not RM_IsStr(tz) or tz = "" or Instr(1, tz, " ") > 0 or Instr(1, tz, "/") = 0 then return "UTC"
    return tz
end function

' ---------------------------------------------------------------- sesión

function Sp_LoadSession() as Object
    s = RM_RegReadJson("sp_session")
    if not RM_IsAA(s) then s = {}
    for each k in ["a", "c", "cid", "did", "cv"]
        if not RM_IsStr(s[k]) then s[k] = ""
    end for
    for each k in ["ae", "ce"]
        if not RM_IsNum(s[k]) then s[k] = 0
    end for
    if not RM_IsAA(s.ck) then s.ck = {}
    return s
end function

function Sp_Usable(token as String, expiry as Dynamic) as Boolean
    return token <> "" and (expiry <= 0 or RM_Now() < expiry - 60)
end function

function Sp_Ready(s as Object) as Boolean
    return Sp_Usable(s.a, s.ae) and Sp_Usable(s.c, s.ce) and s.cv <> ""
end function

function Sp_CookieHeader(s as Object) as String
    parts = []
    for each name in s.ck
        parts.Push(name + "=" + s.ck[name])
    end for
    return parts.Join("; ")
end function

function Sp_KeepCookies(s as Object, response as Object) as Void
    re = CreateObject("roRegex", "^([^=;]+)=([^;]*)", "")
    for each line in RM_HeaderValues(response.headers, "Set-Cookie")
        m = re.Match(line)
        if m.Count() > 2 then
            name = m[1].Trim()
            ' Solo las cookies de la sesión: el registro es pequeño.
            if Left(name, 3) = "sp_" then
                s.ck[name] = m[2].Trim()
                if name = "sp_t" then s.did = m[2].Trim()
            end if
        end if
    end for
end function

function Sp_Totp() as String
    secret = [44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78]
    joined = ""
    for i = 0 to secret.Count() - 1
        joined = joined + RM_Xor(secret[i], (i mod 33) + 9).ToStr()
    end for
    counter = Int(RM_Now() / 30)
    msg = CreateObject("roByteArray")
    for i = 0 to 3
        msg.Push(0)
    end for
    msg.Push((counter >> 24) and 255)
    msg.Push((counter >> 16) and 255)
    msg.Push((counter >> 8) and 255)
    msg.Push(counter and 255)
    key = CreateObject("roByteArray")
    key.FromAsciiString(joined)
    hmac = CreateObject("roHMAC")
    if hmac.Setup("sha1", key) <> 0 then throw "Esta tele no puede calcular HMAC-SHA1"
    h = hmac.Process(msg)
    o = h[h.Count() - 1] and 15
    code = ((h[o] and 127) << 24) or (h[o + 1] << 16) or (h[o + 2] << 8) or h[o + 3]
    return RM_PadLeft((code mod 1000000).ToStr(), 6, "0")
end function

function Sp_OpenPage(s as Object) as Void
    headers = { "User-Agent": RM_BrowserUA(), "Accept-Language": Sp_AcceptLanguage() }
    if s.ck.Count() > 0 then headers["Cookie"] = Sp_CookieHeader(s)
    response = RM_Get("https://open.spotify.com", headers)
    if not response.ok then throw "Spotify no respondió (HTTP " + response.code.ToStr() + ")"
    Sp_KeepCookies(s, response)
    re = CreateObject("roRegex", "<script id=" + Chr(34) + "appServerConfig" + Chr(34) + " type=" + Chr(34) + "text/plain" + Chr(34) + ">([^<]+)</script>", "")
    m = re.Match(response.body)
    if m.Count() > 1 then
        ba = CreateObject("roByteArray")
        ba.FromBase64String(m[1])
        cfg = ParseJson(ba.ToAsciiString())
        if RM_IsAA(cfg) and RM_Str(cfg, ["clientVersion"]) <> "" then s.cv = RM_Str(cfg, ["clientVersion"])
    end if
    if s.cv = "" then throw "Spotify cambió su página web"
end function

function Sp_AccessToken(s as Object) as Void
    code = Sp_Totp()
    url = "https://open.spotify.com/api/token?reason=init&productType=web-player&totp=" + code + "&totpVer=61&totpServer=" + code
    headers = { "User-Agent": RM_BrowserUA(), "Accept": "application/json" }
    if s.ck.Count() > 0 then headers["Cookie"] = Sp_CookieHeader(s)
    response = RM_Get(url, headers)
    if not response.ok then throw "Spotify rechazó la sesión anónima (HTTP " + response.code.ToStr() + ")"
    Sp_KeepCookies(s, response)
    data = RM_ParseJson(response.body)
    s.a = RM_Str(data, ["accessToken"])
    if s.a = "" then throw "Spotify no entregó acceso"
    expiry = RM_Num(data, ["accessTokenExpirationTimestampMs"])
    if expiry > 100000000000& then expiry = expiry / 1000
    s.ae = Int(expiry)
    if RM_Str(data, ["clientId"]) <> "" then s.cid = RM_Str(data, ["clientId"])
end function

function Sp_ClientToken(s as Object) as Void
    if s.did = "" then
        s.did = LCase(CreateObject("roDeviceInfo").GetRandomUUID().Replace("-", ""))
    end if
    sdk = RM_J(["device_brand", "unknown", "device_model", "unknown", "os", "windows", "os_version", "NT 10.0", "device_id", s.did, "device_type", "computer"])
    payload = RM_J(["client_data", RM_J(["client_version", s.cv, "client_id", s.cid, "js_sdk_data", sdk])])
    response = RM_Post("https://clienttoken.spotify.com/v1/clienttoken", FormatJson(payload), {
        "Content-Type": "application/json", "Accept": "application/json", "User-Agent": RM_BrowserUA()
    })
    if not response.ok then throw "Spotify no entregó el token de cliente (HTTP " + response.code.ToStr() + ")"
    data = RM_ParseJson(response.body)
    if RM_Str(data, ["response_type"]) <> "RESPONSE_GRANTED_TOKEN_RESPONSE" then throw "Spotify pidió una verificación"
    s.c = RM_Str(data, ["granted_token", "token"])
    seconds = RM_Num(data, ["granted_token", "expires_after_seconds"])
    if seconds > 0 then
        s.ce = RM_Now() + Int(seconds)
    else
        s.ce = 0
    end if
end function

function Sp_Session(forceNew = false as Boolean) as Object
    if forceNew then
        s = Sp_LoadSession()
        s.a = ""
        s.c = ""
        s.ae = 0
        s.ce = 0
        s.cv = ""
        s.ck = {}
        s.did = ""
    else
        s = Sp_LoadSession()
    end if
    if Sp_Ready(s) then return s
    if s.cv = "" or s.did = "" then Sp_OpenPage(s)
    if not Sp_Usable(s.a, s.ae) then Sp_AccessToken(s)
    if not Sp_Usable(s.c, s.ce) then Sp_ClientToken(s)
    RM_RegWrite("sp_session", FormatJson(s))
    return s
end function

function Sp_Query(op as String, variables as Object) as Object
    attempt = 0
    while true
        s = Sp_Session(attempt > 0)
        payload = RM_J(["variables", variables, "operationName", op, "extensions", RM_J(["persistedQuery", RM_J(["version", 1, "sha256Hash", Sp_Hash(op)])])])
        response = RM_Post("https://api-partner.spotify.com/pathfinder/v2/query", FormatJson(payload), {
            "Authorization": "Bearer " + s.a, "Client-Token": s.c, "Spotify-App-Version": s.cv,
            "Content-Type": "application/json", "Accept": "application/json",
            "Accept-Language": Sp_AcceptLanguage(), "User-Agent": RM_BrowserUA()
        }, 25000)
        tokenProblem = response.code = 401 or (response.code = 400 and Instr(1, LCase(response.body), "token") > 0)
        if tokenProblem and attempt = 0 then
            attempt = 1
        else
            if not response.ok then throw "Spotify respondió HTTP " + response.code.ToStr() + " a " + op
            data = RM_ParseJson(response.body)
            if not RM_IsAA(data) then throw "Respuesta de Spotify no válida"
            return data
        end if
    end while
    return {}
end function

' ---------------------------------------------------------------- formato

function Sp_IdOf(uri as String) as String
    parts = uri.Split(":")
    if parts.Count() = 0 then return ""
    return parts[parts.Count() - 1]
end function

' La imagen de unos 300 px (portadas ab67616d00001e02), o la más grande si no hay.
function Sp_Image(value as Dynamic) as String
    sources = invalid
    if RM_IsArr(value) then
        sources = value
    else if RM_IsAA(value) then
        sources = RM_At(value, ["sources"])
        if not RM_IsArr(sources) then sources = RM_At(value, ["items", 0, "sources"])
    end if
    if not RM_IsArr(sources) then return ""
    best = ""
    bestWidth = -1
    fallback = ""
    fallbackWidth = -1
    for each src in sources
        url = RM_Str(src, ["url"])
        if Left(url, 8) = "https://" then
            w = RM_Num(src, ["width"])
            if w >= 280 and (bestWidth < 0 or w < bestWidth) then
                best = url
                bestWidth = w
            end if
            if w > fallbackWidth then
                fallback = url
                fallbackWidth = w
            end if
        end if
    end for
    if best = "" then best = fallback
    return best.Replace("ab67616d0000b273", "ab67616d00001e02")
end function

' Portada grande (640 px) para el reproductor.
function Sp_BigCover(url as String) as String
    return url.Replace("ab67616d00001e02", "ab67616d0000b273")
end function

function Sp_Artists(value as Dynamic) as Object
    list = invalid
    if RM_IsArr(value) then
        list = value
    else
        list = RM_Arr(value, ["items"])
    end if
    out = []
    for each raw in list
        if RM_IsAA(raw) then
            item = raw
            if RM_IsAA(raw.data) then item = raw.data
            name = RM_Str(item, ["profile", "name"])
            if name = "" then name = RM_Str(item, ["name"])
            id = RM_Str(item, ["id"])
            if id = "" then id = Sp_IdOf(RM_Str(item, ["uri"]))
            if name <> "" or id <> "" then out.Push({ id: id, name: name })
        end if
    end for
    return out
end function

function Sp_ArtistNames(entries as Object) as String
    seen = {}
    names = []
    for each e in entries
        n = e.name.Trim()
        if n <> "" and not seen.DoesExist(LCase(n)) then
            seen[LCase(n)] = true
            names.Push(n)
        end if
    end for
    return names.Join(", ")
end function

function Sp_Year(value as Dynamic) as String
    text = ""
    if RM_IsStr(value) then
        text = value
    else if RM_IsAA(value) then
        text = RM_Str(value, ["isoString"])
        if text = "" then text = RM_Str(value, ["year"])
    end if
    return Left(text, 4)
end function

function Sp_Track(data as Object, album = invalid as Dynamic) as Dynamic
    id = RM_Str(data, ["id"])
    if id = "" then id = Sp_IdOf(RM_Str(data, ["uri"]))
    name = RM_Str(data, ["name"])
    if Len(id) <> 22 or name = "" then return invalid
    artists = Sp_Artists(data.Lookup("artists"))
    if artists.Count() = 0 then
        artists = Sp_Artists(data.Lookup("firstArtist"))
        artists.Append(Sp_Artists(data.Lookup("otherArtists")))
    end if
    albumData = RM_Obj(data, ["albumOfTrack"])
    if albumData = invalid then albumData = album
    if albumData = invalid then albumData = {}
    albumId = RM_Str(albumData, ["id"])
    if albumId = "" then albumId = Sp_IdOf(RM_Str(albumData, ["uri"]))
    duration = RM_Num(data, ["duration", "totalMilliseconds"])
    if duration <= 0 then duration = RM_Num(data, ["trackDuration", "totalMilliseconds"])
    artistId = ""
    if artists.Count() > 0 then artistId = artists[0].id
    return {
        type: "track", id: id, name: name, artists: Sp_ArtistNames(artists), artist_id: artistId,
        album: RM_Str(albumData, ["name"]), album_id: albumId, cover: Sp_Image(albumData.Lookup("coverArt")),
        color: Sp_Color(albumData.Lookup("coverArt")),
        duration: duration, year: Sp_Year(albumData.Lookup("date")),
        explicit: RM_Str(data, ["contentRating", "label"]) = "EXPLICIT"
    }
end function

function Sp_Album(data as Object) as Dynamic
    id = RM_Str(data, ["id"])
    if id = "" then id = Sp_IdOf(RM_Str(data, ["uri"]))
    name = RM_Str(data, ["name"])
    if id = "" or name = "" then return invalid
    artists = Sp_Artists(data.Lookup("artists"))
    artistId = ""
    if artists.Count() > 0 then artistId = artists[0].id
    return {
        type: "album", id: id, name: name, artists: Sp_ArtistNames(artists), artist_id: artistId,
        cover: Sp_Image(data.Lookup("coverArt")), year: Sp_Year(data.Lookup("date")),
        album_type: LCase(RM_Str(data, ["type"])), total: RM_Num(data, ["tracks", "totalCount"])
    }
end function

function Sp_ArtistItem(data as Object) as Dynamic
    id = RM_Str(data, ["id"])
    if id = "" then id = Sp_IdOf(RM_Str(data, ["uri"]))
    name = RM_Str(data, ["profile", "name"])
    if name = "" then name = RM_Str(data, ["name"])
    if id = "" or name = "" then return invalid
    return { type: "artist", id: id, name: name, artists: "", cover: Sp_Image(RM_Obj(data, ["visuals", "avatarImage"])) }
end function

function Sp_PlaylistItem(data as Object) as Dynamic
    id = RM_Str(data, ["id"])
    if id = "" then id = Sp_IdOf(RM_Str(data, ["uri"]))
    name = RM_Str(data, ["name"])
    if id = "" or name = "" then return invalid
    cover = Sp_Image(RM_Obj(data, ["images", "items", 0]))
    if cover = "" then cover = Sp_Image(data.Lookup("images"))
    owner = RM_Str(data, ["ownerV2", "data", "name"])
    return { type: "playlist", id: id, name: name, artists: owner, owner: owner, cover: cover }
end function

function Sp_Content(item as Object) as Dynamic
    for each path in [["item", "data"], ["data"], ["track"], ["itemV2", "data"]]
        v = RM_Obj(item, path)
        if v <> invalid then return v
    end for
    return invalid
end function

function Sp_ParseByUri(item as Object) as Dynamic
    parts = RM_Str(item, ["uri"]).Split(":")
    if parts.Count() < 2 then return invalid
    kind = parts[1]
    if kind = "track" then return Sp_Track(item)
    if kind = "album" then return Sp_Album(item)
    if kind = "artist" then return Sp_ArtistItem(item)
    if kind = "playlist" then return Sp_PlaylistItem(item)
    return invalid
end function

' ---------------------------------------------------------------- operaciones

' filter: "all", "tracks", "albums", "artists" o "playlists".
function Sp_Search(text as String, filter as String, limit = 30 as Integer) as Object
    vars = RM_J(["searchTerm", Left(text.Trim(), 200), "offset", 0, "limit", limit, "numberOfTopResults", 5,
        "includeAudiobooks", false, "includeArtistHasConcertsField", false, "includePreReleases", true, "includeAuthors", false])
    data = RM_Obj(Sp_Query("searchDesktop", vars), ["data", "searchV2"])
    results = []
    if data = invalid then return results
    seen = {}
    wantAll = filter = "" or filter = "all"
    if wantAll then
        firstArtist = RM_Obj(data, ["artists", "items", 0])
        if firstArtist <> invalid then
            content = Sp_Content(firstArtist)
            if content <> invalid then
                top = Sp_ArtistItem(content)
                if top <> invalid and RM_Normalize(top.name) = RM_Normalize(text) then Sp_AddUnique(results, seen, top)
            end if
        end if
    end if
    sections = [
        { name: "tracks", field: "tracksV2", all: limit }
        { name: "albums", field: "albumsV2", all: 6 }
        { name: "artists", field: "artists", all: 3 }
        { name: "playlists", field: "playlists", all: 6 }
    ]
    for each sec in sections
        if wantAll or filter = sec.name then
            count = 0
            for each item in RM_Arr(data, [sec.field, "items"])
                content = invalid
                if RM_IsAA(item) then content = Sp_Content(item)
                if content <> invalid and (not wantAll or count < sec.all) then
                    parsed = invalid
                    if sec.name = "tracks" then
                        parsed = Sp_Track(content)
                    else if sec.name = "albums" then
                        parsed = Sp_Album(content)
                    else if sec.name = "artists" then
                        parsed = Sp_ArtistItem(content)
                    else
                        parsed = Sp_PlaylistItem(content)
                    end if
                    if parsed <> invalid then
                        if Sp_AddUnique(results, seen, parsed) then count = count + 1
                    end if
                end if
            end for
        end if
    end for
    return results
end function

function Sp_AddUnique(results as Object, seen as Object, item as Object) as Boolean
    key = item.type + ":" + item.id
    if seen.DoesExist(key) then return false
    seen[key] = true
    results.Push(item)
    return true
end function

function Sp_Home() as Object
    data = RM_Obj(Sp_Query("home", RM_J(["timeZone", Sp_TimeZone()])), ["data", "home"])
    if data = invalid then data = {}
    sections = []
    for each section in RM_Arr(data, ["sectionContainer", "sections", "items"])
        title = RM_Str(section, ["data", "title", "text"])
        if title <> "" then
            items = []
            for each entry in RM_Arr(section, ["sectionItems", "items"])
                item = RM_Obj(entry, ["content", "data"])
                if item <> invalid then
                    parsed = Sp_ParseByUri(item)
                    if parsed <> invalid then items.Push(parsed)
                end if
            end for
            if items.Count() > 0 then sections.Push({ title: title, items: items })
        end if
    end for
    return { greeting: RM_Str(data, ["greeting", "text"]), sections: sections }
end function

function Sp_AlbumDetail(id as String) as Object
    tracks = []
    info = invalid
    offset = 0
    while offset < 1000
        vars = RM_J(["uri", "spotify:album:" + id, "locale", "", "offset", offset, "limit", 300])
        data = RM_Obj(Sp_Query("getAlbum", vars), ["data", "albumUnion"])
        if data = invalid then exit while
        if info = invalid then info = data
        items = RM_Arr(data, ["tracksV2", "items"])
        for each item in items
            t = RM_Obj(item, ["track"])
            if t <> invalid then
                parsed = Sp_Track(t, data)
                if parsed <> invalid then tracks.Push(parsed)
            end if
        end for
        offset = offset + items.Count()
        if items.Count() = 0 or offset >= RM_Num(data, ["tracksV2", "totalCount"]) then exit while
    end while
    summary = invalid
    if info <> invalid then summary = Sp_Album(info)
    if summary = invalid then summary = { type: "album", id: id, name: "", artists: "", cover: "", year: "" }
    summary.tracks = tracks
    return summary
end function

function Sp_PlaylistDetail(id as String) as Object
    tracks = []
    info = invalid
    offset = 0
    while offset < 1000
        vars = RM_J(["uri", "spotify:playlist:" + id, "offset", offset, "limit", 300, "enableWatchFeedEntrypoint", false])
        data = RM_Obj(Sp_Query("fetchPlaylist", vars), ["data", "playlistV2"])
        if data = invalid then exit while
        if info = invalid then info = data
        items = RM_Arr(data, ["content", "items"])
        for each item in items
            t = RM_Obj(item, ["itemV2", "data"])
            if t <> invalid and RM_Str(t, ["__typename"]) <> "LocalTrack" then
                parsed = Sp_Track(t)
                if parsed <> invalid then tracks.Push(parsed)
            end if
        end for
        offset = offset + items.Count()
        if items.Count() = 0 or offset >= RM_Num(data, ["content", "totalCount"]) then exit while
    end while
    summary = invalid
    if info <> invalid then summary = Sp_PlaylistItem(info)
    if summary = invalid then summary = { type: "playlist", id: id, name: "", artists: "", cover: "" }
    summary.tracks = tracks
    return summary
end function

function Sp_ArtistDetail(id as String) as Object
    data = RM_Obj(Sp_Query("queryArtistOverview", RM_J(["uri", "spotify:artist:" + id, "locale", ""])), ["data", "artistUnion"])
    if data = invalid then data = {}
    top = []
    for each item in RM_Arr(data, ["discography", "topTracks", "items"])
        t = RM_Obj(item, ["track"])
        if t <> invalid then
            parsed = Sp_Track(t)
            if parsed <> invalid then top.Push(parsed)
        end if
    end for
    albums = []
    offset = 0
    while offset < 200
        page = invalid
        try
            vars = RM_J(["uri", "spotify:artist:" + id, "offset", offset, "limit", 50, "order", "DATE_DESC"])
            page = RM_Obj(Sp_Query("queryArtistDiscographyAll", vars), ["data", "artistUnion", "discography", "all"])
        catch e
            print "RMusic: discografía incompleta: "; RM_ErrorText(e)
        end try
        if page = invalid then exit while
        items = RM_Arr(page, ["items"])
        for each item in items
            release = RM_Obj(item, ["releases", "items", 0])
            if release <> invalid then
                parsed = Sp_Album(release)
                if parsed <> invalid then albums.Push(parsed)
            end if
        end for
        offset = offset + items.Count()
        if items.Count() = 0 or offset >= RM_Num(page, ["totalCount"]) then exit while
    end while
    return {
        type: "artist", id: id, name: RM_Str(data, ["profile", "name"]), artists: "",
        cover: Sp_Image(RM_Obj(data, ["visuals", "avatarImage"])), top: top, albums: albums
    }
end function

' Color de la portada que calcula Spotify (#RRGGBB), o "" si no lo trae.
function Sp_Color(coverArt as Dynamic) as String
    for each name in ["colorDark", "colorRaw"]
        hex = RM_Str(coverArt, ["extractedColors", name, "hex"])
        if Len(hex) = 7 and Left(hex, 1) = "#" then return hex
    end for
    return ""
end function

' Color de la portada de un álbum (getAlbum trae extractedColors aunque getTrack no).
function Sp_AlbumColor(id as String) as String
    data = RM_Obj(Sp_Query("getAlbum", RM_J(["uri", "spotify:album:" + id, "locale", "", "offset", 0, "limit", 1])), ["data", "albumUnion"])
    if data = invalid then return ""
    return Sp_Color(data.Lookup("coverArt"))
end function

function Sp_TrackInfo(id as String) as Dynamic
    data = RM_Obj(Sp_Query("getTrack", RM_J(["uri", "spotify:track:" + id])), ["data", "trackUnion"])
    if data = invalid then return invalid
    return Sp_Track(data)
end function

' Canciones populares de un artista (solo la consulta de resumen: rápida).
function Sp_ArtistTop(id as String) as Object
    data = RM_Obj(Sp_Query("queryArtistOverview", RM_J(["uri", "spotify:artist:" + id, "locale", ""])), ["data", "artistUnion"])
    top = []
    for each item in RM_Arr(data, ["discography", "topTracks", "items"])
        t = RM_Obj(item, ["track"])
        if t <> invalid then
            parsed = Sp_Track(t)
            if parsed <> invalid then top.Push(parsed)
        end if
    end for
    return top
end function

' Radio: canciones parecidas a las semillas (populares de sus artistas), sin las ya escuchadas.
' Sin artistas conocidos, usa las tendencias de Inicio.
function Sp_Radio(seeds as Object, exclude as Object) as Object
    skip = {}
    skip.SetModeCaseSensitive()
    for each id in exclude
        skip[id] = true
    end for
    artistIds = []
    for each s in seeds
        aid = RM_Str(s, ["artist_id"])
        if aid = "" and RM_Str(s, ["artists"]) <> "" then
            found = Sp_Search(RM_Str(s, ["artists"]).Split(",")[0].Trim(), "artists", 3)
            if found.Count() > 0 then aid = found[0].id
        end if
        if aid <> "" and not RM_Contains(artistIds, aid) and artistIds.Count() < 3 then artistIds.Push(aid)
    end for
    pool = []
    for each aid in artistIds
        try
            pool.Append(Sp_ArtistTop(aid))
        catch e
            print "RMusic radio: "; RM_ErrorText(e)
        end try
    end for
    if pool.Count() < 5 then
        for each section in Sp_Home().sections
            for each it in section.items
                if it.type = "track" then pool.Push(it)
            end for
        end for
    end if
    out = []
    for each t in pool
        if not skip.DoesExist(t.id) then
            skip[t.id] = true
            out.Push(t)
        end if
    end for
    ' Mezcla para que no suene siempre igual.
    for i = out.Count() - 1 to 1 step -1
        j = Rnd(i + 1) - 1
        tmp = out[i]
        out[i] = out[j]
        out[j] = tmp
    end for
    result = []
    for each t in out
        if result.Count() < 15 then result.Push(t)
    end for
    return result
end function
