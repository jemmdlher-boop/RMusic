package com.rmusic.player.playback

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers how each online song got its audio (saved on the phone, precached head, prepared
 * link or a new one) so the start time shown to the user can say where the time went.
 */
internal object PlaybackDiagnostics {
    private val notes = ConcurrentHashMap<String, String>()

    fun clear(key: String) { notes.remove(key) }

    /** Keeps the first explanation for a start; later renewals do not replace it. */
    fun note(key: String, text: String) { notes.putIfAbsent(key, text) }

    fun describe(uri: Uri): String? {
        if (uri.scheme != "rmusic-online") return null
        val request = OnlineStreamRequest(uri.getQueryParameter("source").orEmpty(), uri.getQueryParameter("track").orEmpty())
        if (request.source.isBlank() || request.trackJson.isBlank()) return null
        return notes[OnlineTrackCache.keyOf(request)]
    }
}
