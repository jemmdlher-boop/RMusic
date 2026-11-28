' Prueba del buscador de videoclips oficiales y del manifiesto DASH (simulador brs-node).
sub Main()
    songs = [
        { type: "track", id: "4qXUeT5vZRXdDw4ZfzoBdW", name: "De Música Ligera", artists: "Soda Stereo", duration: 213453 }
        { type: "track", id: "0VjIjW4GlUZAMYd2vXMi3b", name: "Blinding Lights", artists: "The Weeknd", duration: 200040 }
        { type: "track", id: "3n3Ppam7vgaVa1iaRUc9Lp", name: "Mr. Brightside", artists: "The Killers", duration: 222973 }
        { type: "track", id: "5uIRujGRZv5t4fGKkUTv4n", name: "Clair de Lune", artists: "Claude Debussy", duration: 300000 }
    ]
    for each song in songs
        try
            clips = Mv_Find(song.name, song.artists, song.duration)
            print song.name; " · "; song.artists; ": clips "; FormatJson(clips)
            if clips.Count() > 0 then
                r = Mv_Prepare(song, "", "tmp:/mv.mpd")
                print "     preparado: "; FormatJson(r)
            end if
        catch e
            print "FALLA "; song.name; ": "; RM_ErrorText(e)
        end try
    end for
    print "== color del álbum: "; Sp_AlbumColor("0hyq754QnaKHYpH32QnWqs")
end sub
