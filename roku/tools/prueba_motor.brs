' Prueba del motor BrightScript del canal (los mismos archivos de components/engine) contra la red
' real, con el simulador brs-node en la PC:
'   npx brs-cli components/engine/Util.brs components/engine/Http.brs components/engine/Store.brs ^
'     components/engine/Spotify.brs components/engine/YouTube.brs components/engine/Lyrics.brs tools/prueba_motor.brs

sub Main()
    fails = 0
    print "== TOTP v61: "; Sp_Totp()
    t0 = CreateObject("roTimespan")
    s = invalid
    try
        s = Sp_Session(true)
        print "OK   sesión de Spotify en "; t0.TotalMilliseconds(); " ms  clientVersion="; s.cv; " sp_t="; Left(s.did, 8)
    catch e
        print "FALLA sesión: "; RM_ErrorText(e)
        fails = fails + 1
    end try

    print "== Inicio  (Accept-Language "; Sp_AcceptLanguage(); ", timeZone "; Sp_TimeZone(); ")"
    try
        home = Sp_Home()
        covers = 0
        for each sec in home.sections
            for each it in sec.items
                if Instr(1, it.cover, "ab67616d00001e02") > 0 then covers = covers + 1
            end for
        end for
        print "OK   "; home.sections.Count(); " secciones, "; covers; " portadas de 300 px; saludo: "; home.greeting
        if home.sections.Count() > 0 then print "     "; home.sections[0].title; ": "; home.sections[0].items[0].name; " (" ; home.sections[0].items[0].type; ") "; home.sections[0].items[0].cover
        if home.sections.Count() = 0 then fails = fails + 1
    catch e
        print "FALLA Inicio: "; RM_ErrorText(e)
        fails = fails + 1
    end try

    track = invalid
    albumId = ""
    artistId = ""
    playlistId = ""
    for each filter in ["all", "tracks", "albums", "artists", "playlists"]
        try
            items = Sp_Search("Soda Stereo", filter, 30)
            kinds = {}
            for each it in items
                kinds[it.type] = RM_Num(kinds, [it.type]) + 1
                if track = invalid and it.type = "track" then track = it
                if albumId = "" and it.type = "album" then albumId = it.id
                if artistId = "" and it.type = "artist" then artistId = it.id
                if playlistId = "" and it.type = "playlist" then playlistId = it.id
            end for
            print "OK   búsqueda "; filter; ": "; items.Count(); " resultados "; FormatJson(kinds)
            if items.Count() = 0 then fails = fails + 1
        catch e
            print "FALLA búsqueda "; filter; ": "; RM_ErrorText(e)
            fails = fails + 1
        end try
    end for

    try
        a = Sp_AlbumDetail(albumId)
        print "OK   álbum: "; a.name; " · "; a.artists; " · "; a.tracks.Count(); " canciones · "; a.cover
        p = Sp_PlaylistDetail(playlistId)
        print "OK   playlist: "; p.name; " · "; p.owner; " · "; p.tracks.Count(); " canciones"
        r = Sp_ArtistDetail(artistId)
        print "OK   artista: "; r.name; " · "; r.top.Count(); " populares · "; r.albums.Count(); " lanzamientos"
        if a.tracks.Count() = 0 or p.tracks.Count() = 0 or r.top.Count() = 0 then fails = fails + 1
    catch e
        print "FALLA detalle: "; RM_ErrorText(e)
        fails = fails + 1
    end try

    print "== YouTube Music: "; track.name; " · "; track.artists; " · "; track.duration; " ms"
    RM_RegDelete("yt_matches")
    link = invalid
    try
        print "     visitorData "; Left(Yt_Visitor(true), 12); "…"
        link = Yt_Resolve(track, 0)
        print "OK   enlace "; link.client; " itag "; link.itag; " "; link.mime; " "; link.length; " bytes, video "; link.videoId
        print "     coincidencia guardada: "; FormatJson(Yt_SavedMatch(track.id))
    catch e
        print "FALLA enlace: "; RM_ErrorText(e)
        fails = fails + 1
    end try

    if link <> invalid then
        ' Mismo pedido que PrepareTask: rango de 1 MB con el User-Agent del cliente.
        port = CreateObject("roMessagePort")
        for each range in ["0-1048575", "1048576-2097151"]
            xfer = RM_NewTransfer(link.url, { "User-Agent": link.ua, "Range": "bytes=" + range }, port)
            xfer.AsyncGetToString()
            msg = Wait(30000, port)
            code = -28
            size = 0
            if msg <> invalid then
                code = msg.GetResponseCode()
                size = Len(msg.GetString())
            end if
            print "     rango "; range; " -> HTTP "; code
            if code <> 206 then fails = fails + 1
        end for
        skip1 = invalid
        try
            skip1 = Yt_Resolve(track, 1)
            print "OK   candidato siguiente (skip 1): "; skip1.client; " itag "; skip1.itag; " video "; skip1.videoId
        catch e
            print "     sin candidato siguiente: "; RM_ErrorText(e)
        end try
        try
            clip = Yt_Clip(link.videoId)
            print "OK   videoclip "; clip.format; " itag "; clip.itag; " "; clip.url
            if clip.format = "dash" then print "     "; Left(ReadAsciiFile(clip.url), 300); "…"
        catch e
            print "     sin videoclip: "; RM_ErrorText(e)
        end try
    end if

    try
        ly = Ly_Find(track)
        print "OK   letra: "; ly.lines.Count(); " líneas sincronizadas"
        if ly.lines.Count() > 2 then print "     ["; RM_Clock(ly.lines[2].t); "] "; ly.lines[2].text
    catch e
        print "FALLA letra: "; RM_ErrorText(e)
        fails = fails + 1
    end try

    print "== Normalización: "; RM_Normalize("¿Cómo Te Llamás? (Remasterizado 2007) – Ñandú"); " / overlap "; RM_Overlap("De Música Ligera", "De Música Ligera (Remasterizado 2007)")
    print "== Registro usado (bytes aprox.): "; Len(RM_RegRead("sp_session")) + Len(RM_RegRead("yt_matches")) + Len(RM_RegRead("yt_visitor"))
    print ""
    print "Resultado: "; fails; " fallas"
end sub
