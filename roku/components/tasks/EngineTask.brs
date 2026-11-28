' Ejecuta una operación del motor en su propio hilo y deja el resultado en m.top.result.

sub init()
    m.top.functionName = "runTask"
end sub

sub runTask()
    req = m.top.request
    op = RM_Str(req, ["op"])
    res = { op: op, ok: true, tag: req.tag }
    try
        if op = "warmup" then
            Sp_Session()
            Yt_Visitor()
        else if op = "home" then
            res.data = Sp_Home()
        else if op = "search" then
            res.text = RM_Str(req, ["text"])
            res.filter = RM_Str(req, ["filter"])
            res.data = Sp_Search(res.text, res.filter, 30)
        else if op = "details" then
            kind = RM_Str(req, ["kind"])
            id = RM_Str(req, ["id"])
            if kind = "album" then
                res.data = Sp_AlbumDetail(id)
            else if kind = "playlist" then
                res.data = Sp_PlaylistDetail(id)
            else if kind = "artist" then
                res.data = Sp_ArtistDetail(id)
            else
                throw "Tipo no compatible: " + kind
            end if
        else if op = "lyrics" then
            res.data = Ly_Find(req.track, RM_Str(req, ["videoId"]))
            res.id = RM_Str(req, ["track", "id"])
        else if op = "musicVideo" then
            res.id = RM_Str(req, ["track", "id"])
            res.data = Mv_Prepare(req.track, RM_Str(req, ["recordingId"]), RM_Str(req, ["path"]), RM_True(req.videoOnly))
        else if op = "color" then
            res.id = RM_Str(req, ["id"])
            res.color = Sp_AlbumColor(RM_Str(req, ["albumId"]))
        else if op = "radio" then
            res.data = Sp_Radio(req.seeds, req.exclude)
        else if op = "fetchQueue" then
            response = RM_Http("GET", RM_Str(req, ["url"]), { "Accept": "application/json" }, "", 30000)
            if not response.ok then throw "El teléfono respondió HTTP " + response.code.ToStr()
            data = RM_ParseJson(response.body)
            res.data = RM_Arr(data, ["items"])
        else if op = "tracks" then
            ' Datos de canciones por id (cola enviada desde el celular).
            list = []
            for each id in req.ids
                info = invalid
                try
                    info = Sp_TrackInfo(id)
                catch e
                    print "RMusic: sin datos de "; id; ": "; RM_ErrorText(e)
                end try
                if info <> invalid then list.Push(info)
            end for
            res.data = list
        else
            throw "Operación desconocida: " + op
        end if
    catch e
        res.ok = false
        res.error = RM_ErrorText(e)
        print "RMusic EngineTask "; op; ": "; res.error
    end try
    m.top.result = res
end sub
