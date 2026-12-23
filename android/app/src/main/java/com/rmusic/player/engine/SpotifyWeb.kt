package com.rmusic.player.engine

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Spotify catalog through the anonymous session of the web player (open.spotify.com): search,
 * Home, albums, artists, playlists and covers. No account and no developer credentials.
 */
internal object SpotifyWeb {
    private const val TAG = "RMusicSpotify"
    private const val PREFS = "rmusic_engine"
    private const val SESSION_KEY = "spotify_session"
    private const val QUERY_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val EXPIRY_SKEW_MS = 60_000L
    // The web player's current TOTP secret (version 61), stored obfuscated exactly as it ships.
    private const val TOTP_VERSION = 61
    private val TOTP_SECRET = intArrayOf(44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78)

    private object Hash {
        const val SEARCH = "fcad5a3e0d5af727fb76966f06971c19cfa2275e6ff7671196753e008611873c"
        const val HOME = "3a67ee0ea6abad2ebad2e588a9aa130fc98d6b553f5b05ac6467503d02133bdc"
        const val ALBUM = "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10"
        const val TRACK = "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294"
        const val ARTIST = "446130b4a0aa6522a686aafccddb0ae849165b5e0436fd802f96e0243617b5d8"
        const val DISCOGRAPHY = "5e07d323febb57b4a56a42abbf781490e58764aa45feb6e3dc0591564fc56599"
        const val PLAYLIST = "bb67e0af06e8d6f52b531f97468ee4acd44cd0f82b988e15c2ea47b1148efc77"
    }

    private class Session(
        var accessToken: String = "", var accessExpiry: Long = 0L,
        var clientToken: String = "", var clientExpiry: Long = 0L,
        var clientId: String = "", var deviceId: String = "", var clientVersion: String = "",
        val cookies: MutableMap<String, String> = linkedMapOf()
    ) {
        fun usable(token: String, expiry: Long) = token.isNotBlank() && (expiry <= 0L || System.currentTimeMillis() < expiry - EXPIRY_SKEW_MS)
        fun ready() = usable(accessToken, accessExpiry) && usable(clientToken, clientExpiry) && clientVersion.isNotBlank()
        fun toJson(): JSONObject = JSONObject().put("accessToken", accessToken).put("accessExpiry", accessExpiry)
            .put("clientToken", clientToken).put("clientExpiry", clientExpiry).put("clientId", clientId)
            .put("deviceId", deviceId).put("clientVersion", clientVersion).put("cookies", JSONObject(cookies as Map<*, *>))
        companion object {
            fun from(json: JSONObject) = Session(json.optString("accessToken"), json.optLong("accessExpiry"),
                json.optString("clientToken"), json.optLong("clientExpiry"), json.optString("clientId"),
                json.optString("deviceId"), json.optString("clientVersion")).apply {
                json.optJSONObject("cookies")?.let { saved -> saved.keys().forEach { cookies[it] = saved.optString(it) } }
            }
        }
    }

    private val lock = Any()
    @Volatile private var session: Session? = null

    /** The last time the session could not be opened for lack of connection, and with which network. */
    private class Outage(val error: NoConnectionException, val at: Long, val network: Int)
    private var outage: Outage? = null

    // ---------------------------------------------------------------- session

    private fun loadSession(context: Context): Session {
        session?.let { return it }
        val saved = runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SESSION_KEY, null)?.let { Session.from(JSONObject(it)) }
        }.getOrNull()
        return (saved ?: Session()).also { session = it }
    }

    private fun persist(context: Context, value: Session) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(SESSION_KEY, value.toJson().toString()).apply()
    }

    private fun cookieHeader(value: Session) = value.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun keepCookies(value: Session, response: EngineHttp.Response) {
        for (line in response.header("Set-Cookie")) {
            val match = Regex("^([^=;]+)=([^;]*)").find(line) ?: continue
            val name = match.groupValues[1].trim()
            value.cookies[name] = match.groupValues[2].trim()
            if (name == "sp_t") value.deviceId = match.groupValues[2].trim()
        }
    }

    private fun totp(): String {
        val joined = TOTP_SECRET.mapIndexed { i, b -> (b xor ((i % 33) + 9)).toString() }.joinToString("")
        val counter = System.currentTimeMillis() / 1000L / 30L
        val message = ByteArray(8) { i -> (counter ushr (8 * (7 - i))).toByte() }
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(joined.toByteArray(Charsets.US_ASCII), "HmacSHA1")) }
        val hash = mac.doFinal(message)
        val offset = hash.last().toInt() and 0x0f
        val code = ((hash[offset].toInt() and 0x7f) shl 24) or ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or (hash[offset + 3].toInt() and 0xff)
        return (code % 1_000_000).toString().padStart(6, '0')
    }

    private fun openPage(value: Session) {
        val headers = mutableMapOf("User-Agent" to EngineHttp.BROWSER_UA, "Accept-Language" to acceptLanguage())
        if (value.cookies.isNotEmpty()) headers["Cookie"] = cookieHeader(value)
        val response = EngineHttp.get("https://open.spotify.com", headers)
        if (!response.ok) throw IOException("Spotify no respondió (HTTP ${response.code})")
        keepCookies(value, response)
        Regex("<script id=\"appServerConfig\" type=\"text/plain\">([^<]+)</script>").find(response.body)?.let { match ->
            runCatching { JSONObject(String(Base64.decode(match.groupValues[1], Base64.DEFAULT))).optString("clientVersion") }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { value.clientVersion = it }
        }
        if (value.clientVersion.isBlank()) throw IOException("Spotify cambió su página web")
    }

    private fun accessToken(value: Session) {
        val code = totp()
        val url = "https://open.spotify.com/api/token?reason=init&productType=web-player&totp=$code&totpVer=$TOTP_VERSION&totpServer=$code"
        val headers = mutableMapOf("User-Agent" to EngineHttp.BROWSER_UA, "Accept" to "application/json")
        if (value.cookies.isNotEmpty()) headers["Cookie"] = cookieHeader(value)
        val response = EngineHttp.get(url, headers)
        if (!response.ok) throw IOException("Spotify rechazó la sesión anónima (HTTP ${response.code})")
        keepCookies(value, response)
        val data = JSONObject(response.body)
        value.accessToken = data.optString("accessToken").ifBlank { throw IOException("Spotify no entregó acceso") }
        var expiry = data.optLong("accessTokenExpirationTimestampMs")
        if (expiry in 1 until 100_000_000_000L) expiry *= 1000L
        value.accessExpiry = expiry
        value.clientId = data.optString("clientId", value.clientId)
    }

    private fun clientToken(value: Session) {
        if (value.deviceId.isBlank()) value.deviceId = java.util.UUID.randomUUID().toString().replace("-", "")
        val payload = JSONObject().put("client_data", JSONObject()
            .put("client_version", value.clientVersion).put("client_id", value.clientId)
            .put("js_sdk_data", JSONObject().put("device_brand", "unknown").put("device_model", "unknown")
                .put("os", "windows").put("os_version", "NT 10.0").put("device_id", value.deviceId).put("device_type", "computer")))
        val response = EngineHttp.post("https://clienttoken.spotify.com/v1/clienttoken", payload.toString(), mapOf(
            "Content-Type" to "application/json", "Accept" to "application/json", "User-Agent" to EngineHttp.BROWSER_UA))
        if (!response.ok) throw IOException("Spotify no entregó el token de cliente (HTTP ${response.code})")
        val data = JSONObject(response.body)
        if (data.optString("response_type") != "RESPONSE_GRANTED_TOKEN_RESPONSE") throw IOException("Spotify pidió una verificación")
        value.clientToken = data.str("granted_token", "token")
        val seconds = data.long("granted_token", "expires_after_seconds")
        value.clientExpiry = if (seconds > 0) System.currentTimeMillis() + seconds * 1000L else 0L
    }

    /**
     * A usable anonymous session. An expired token is renewed with the saved cookies first; when
     * Spotify refuses that (stale cookies, a rotated web player), the whole session starts over:
     * page, cookies, token and client token. A broken session is never kept, in memory or saved,
     * so one refusal can no longer leave every screen failing until the app's data is cleared.
     *
     * Without connection nobody refused anything: the saved session stays as it is. The token lasts
     * about an hour, so after a long time offline it has always expired, and throwing the session
     * away then made the return of the connection as slow and fragile as a first start.
     *
     * [refused]: the session Spotify just turned down. Several requests are usually refused together
     * (after changing networks, for example); the first one opens the new session for all of them.
     */
    private fun ensureSession(context: Context, refused: Session? = null): Session {
        val asked = android.os.SystemClock.elapsedRealtime()
        return synchronized(lock) {
            // Home asks for many things at once. Those that waited here while another one found out
            // that there is no connection share its answer instead of each waiting for its own.
            outage?.let { if (it.at >= asked && it.network == NetworkMonitor.restored.value) throw NoConnectionException("open.spotify.com", it.error) }
            val network = NetworkMonitor.restored.value
            try {
                openSession(context, refused).also { outage = null }
            } catch (error: NoConnectionException) {
                outage = Outage(error, android.os.SystemClock.elapsedRealtime(), network)
                throw error
            }
        }
    }

    private fun openSession(context: Context, refused: Session?): Session {
        val saved = loadSession(context).takeIf { it !== refused }
        if (saved != null && saved.ready()) return saved
        val started = android.os.SystemClock.elapsedRealtime()
        if (saved != null) {
            try {
                return renew(context, saved).also { Log.i(TAG, "Sesión de Spotify renovada en ${android.os.SystemClock.elapsedRealtime() - started} ms") }
            } catch (error: NoConnectionException) {
                throw error
            } catch (error: IOException) {
                Log.w(TAG, "No se pudo renovar la sesión de Spotify (${error.message}); se abre una nueva")
            }
        }
        session = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(SESSION_KEY).apply()
        return renew(context, Session()).also { Log.i(TAG, "Sesión de Spotify nueva en ${android.os.SystemClock.elapsedRealtime() - started} ms") }
    }

    /** Fills what [base] lacks on a copy; the shared session only changes once everything worked. */
    private fun renew(context: Context, base: Session): Session {
        val next = Session.from(base.toJson())
        if (next.clientVersion.isBlank() || next.deviceId.isBlank()) openPage(next)
        if (!next.usable(next.accessToken, next.accessExpiry)) accessToken(next)
        if (!next.usable(next.clientToken, next.clientExpiry)) clientToken(next)
        session = next
        persist(context, next)
        return next
    }

    /** Opens the anonymous session ahead of the first screen that needs it. */
    fun warmUp(context: Context) { runCatching { ensureSession(context) }.onFailure { Log.w(TAG, "No se pudo abrir la sesión de Spotify", it) } }

    private fun acceptLanguage(): String {
        val locale = Locale.getDefault()
        val tag = locale.toLanguageTag()
        return if (locale.language.isBlank()) "es-MX,es;q=0.9,en;q=0.5" else "$tag,${locale.language};q=0.9,en;q=0.5"
    }

    private fun query(context: Context, operation: String, hash: String, variables: JSONObject): JSONObject {
        var refusedSession: Session? = null
        while (true) {
            val current = ensureSession(context, refusedSession)
            val payload = JSONObject().put("variables", variables).put("operationName", operation)
                .put("extensions", JSONObject().put("persistedQuery", JSONObject().put("version", 1).put("sha256Hash", hash)))
            val response = EngineHttp.post(QUERY_URL, payload.toString(), mapOf(
                "Authorization" to "Bearer ${current.accessToken}", "Client-Token" to current.clientToken,
                "Spotify-App-Version" to current.clientVersion, "Content-Type" to "application/json",
                "Accept" to "application/json", "Accept-Language" to acceptLanguage(), "User-Agent" to EngineHttp.BROWSER_UA))
            // A refused token (expired early, revoked, or a session from another network) means a new session.
            val refused = response.code == 401 || response.code == 403 || response.code == 400 && response.body.contains("token", true)
            if (refused && refusedSession == null) {
                Log.w(TAG, "Spotify rechazó la sesión (HTTP ${response.code}) en $operation; se abre una nueva")
                refusedSession = current
                continue
            }
            if (!response.ok) {
                Log.w(TAG, "Spotify respondió HTTP ${response.code} a $operation")
                throw IOException("Spotify respondió HTTP ${response.code} a $operation")
            }
            return JSONObject(response.body)
        }
    }

    // ---------------------------------------------------------------- formatting

    private fun idOf(uri: String) = uri.substringAfterLast(':')

    /** Largest image, at most the 640 px rendition: plenty for the screen and the file tags. */
    fun bestImage(value: Any?): String {
        val sources = when (value) {
            is JSONArray -> value
            is JSONObject -> value.optJSONArray("sources") ?: value.arr("items", 0, "sources")
            else -> null
        }.objects().filter { it.optString("url").startsWith("https://") }
        if (sources.isEmpty()) return ""
        val best = sources.maxByOrNull { it.optInt("width", 0).toLong() * it.optInt("height", 0) } ?: sources.first()
        return best.optString("url").replace("ab67616d00001e02", "ab67616d0000b273")
    }

    private fun artistEntries(value: Any?): List<Pair<String, String>> = (value as? JSONArray ?: value.arr("items")).objects().mapNotNull { raw ->
        val item = raw.optJSONObject("data") ?: raw
        val name = item.str("profile", "name").ifBlank { item.optString("name") }
        val id = item.optString("id").ifBlank { idOf(item.optString("uri")) }
        if (name.isBlank() && id.isBlank()) null else id to name
    }

    private fun artistNames(entries: List<Pair<String, String>>) =
        entries.map { it.second.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(", ")

    private fun date(value: Any?): String {
        val text = when (value) {
            is String -> value
            is JSONObject -> value.optString("isoString").ifBlank { if (value.has("year")) value.optString("year") else "" }
            else -> ""
        }
        return text.substringBefore('T')
    }

    private fun base(kind: String, id: String, name: String) = JSONObject().put("id", id).put("name", name)
        .put("item_type", kind).put("provider_id", MusicEngine.SOURCE)

    /** One song in the app's shape. [album] fills what album listings leave out. */
    private fun track(data: JSONObject, album: JSONObject? = null): JSONObject? {
        val id = data.optString("id").ifBlank { idOf(data.optString("uri")) }
        val name = data.optString("name")
        if (id.length != 22 || name.isBlank()) return null
        var artists = artistEntries(data.opt("artists"))
        if (artists.isEmpty()) artists = artistEntries(data.opt("firstArtist")) + artistEntries(data.opt("otherArtists"))
        val albumData = data.optJSONObject("albumOfTrack") ?: album ?: JSONObject()
        val albumId = albumData.optString("id").ifBlank { idOf(albumData.optString("uri")) }
        val cover = bestImage(albumData.opt("coverArt"))
        return base("track", id, name)
            .put("spotify_id", id)
            .put("artists", artistNames(artists))
            .put("artist_id", artists.firstOrNull()?.first.orEmpty())
            .put("album_name", albumData.optString("name"))
            .put("album_id", albumId)
            .put("album_artist", artistNames(artistEntries(albumData.opt("artists"))).ifBlank { artistNames(artists) })
            .put("duration_ms", data.long("duration", "totalMilliseconds").takeIf { it > 0 } ?: data.long("trackDuration", "totalMilliseconds"))
            .put("cover_url", cover).put("images", cover)
            .put("release_date", date(albumData.opt("date")))
            .put("track_number", data.optInt("trackNumber", 0))
            .put("disc_number", data.optInt("discNumber", 1))
            .put("explicit", data.str("contentRating", "label") == "EXPLICIT")
            .put("isrc", "")
    }

    private fun album(data: JSONObject): JSONObject? {
        val id = data.optString("id").ifBlank { idOf(data.optString("uri")) }
        val name = data.optString("name")
        if (id.isBlank() || name.isBlank()) return null
        val artists = artistEntries(data.opt("artists"))
        val cover = bestImage(data.opt("coverArt"))
        return base("album", id, name).put("artists", artistNames(artists)).put("artist_id", artists.firstOrNull()?.first.orEmpty())
            .put("cover_url", cover).put("images", cover).put("release_date", date(data.opt("date")))
            .put("album_type", data.optString("type").lowercase(Locale.ROOT))
            .put("total_tracks", data.long("tracks", "totalCount"))
    }

    private fun artist(data: JSONObject): JSONObject? {
        val id = data.optString("id").ifBlank { idOf(data.optString("uri")) }
        val name = data.str("profile", "name").ifBlank { data.optString("name") }
        if (id.isBlank() || name.isBlank()) return null
        val image = bestImage(data.obj("visuals", "avatarImage"))
        return base("artist", id, name).put("image_url", image).put("images", image).put("cover_url", image)
    }

    private fun playlist(data: JSONObject): JSONObject? {
        val id = data.optString("id").ifBlank { idOf(data.optString("uri")) }
        val name = data.optString("name")
        if (id.isBlank() || name.isBlank()) return null
        val cover = bestImage(data.obj("images", "items", 0)).ifBlank { bestImage(data.opt("images")) }
        val owner = data.str("ownerV2", "data", "name")
        return base("playlist", id, name).put("owner", owner).put("artists", owner)
            .put("description", android.text.Html.fromHtml(data.optString("description"), 0).toString())
            .put("cover_url", cover).put("images", cover)
    }

    private fun content(item: JSONObject): JSONObject? = item.obj("item", "data") ?: item.optJSONObject("data")
        ?: item.optJSONObject("track") ?: item.obj("itemV2", "data")

    // ---------------------------------------------------------------- operations

    fun search(context: Context, text: String, filter: String?, limit: Int, offset: Int = 0): List<JSONObject> {
        val wanted = filter?.takeIf { it != "all" }
        val data = query(context, "searchDesktop", Hash.SEARCH, JSONObject().put("searchTerm", text)
            .put("offset", offset).put("limit", limit.coerceIn(1, 50)).put("numberOfTopResults", 5)
            .put("includeAudiobooks", false).put("includeArtistHasConcertsField", false)
            .put("includePreReleases", true).put("includeAuthors", false)).obj("data", "searchV2") ?: return emptyList()
        val results = mutableListOf<JSONObject>()
        fun section(name: String, field: String, all: Int, parse: (JSONObject) -> JSONObject?) {
            if (wanted != null && wanted != name) return
            val parsed = data.arr(field, "items").objects().mapNotNull { item -> content(item)?.let(parse) }
            results += if (wanted == null) parsed.take(all) else parsed
        }
        // A search for an artist's name shows that artist above the songs.
        val topArtist = data.arr("artists", "items").objects().firstOrNull()?.let { content(it) }?.let(::artist)
        if (wanted == null && topArtist != null && normalize(topArtist.optString("name")) == normalize(text)) results += topArtist
        section("tracks", "tracksV2", limit) { track(it) }
        section("albums", "albumsV2", 5) { album(it) }
        section("artists", "artists", 2) { artist(it) }
        section("playlists", "playlists", 4) { playlist(it) }
        return results.distinctBy { it.optString("item_type") + ":" + it.optString("id") }
    }

    fun home(context: Context): JSONObject {
        val data = query(context, "home", Hash.HOME, JSONObject().put("timeZone", java.util.TimeZone.getDefault().id))
            .obj("data", "home") ?: JSONObject()
        val sections = JSONArray()
        for (section in data.arr("sectionContainer", "sections", "items").objects()) {
            val title = section.str("data", "title", "text")
            if (title.isBlank()) continue
            val items = JSONArray()
            for (entry in section.arr("sectionItems", "items").objects()) {
                val item = entry.obj("content", "data") ?: continue
                val parsed = when (item.optString("uri").split(':').getOrNull(1)) {
                    "track" -> track(item)
                    "album" -> album(item)
                    "artist" -> artist(item)
                    "playlist" -> playlist(item)
                    else -> null
                } ?: continue
                items.put(parsed)
            }
            if (items.length() > 0) sections.put(JSONObject().put("title", title).put("items", items))
        }
        return JSONObject().put("greeting", data.str("greeting", "text")).put("sections", sections)
    }

    fun album(context: Context, id: String): JSONObject {
        val tracks = JSONArray()
        var info: JSONObject? = null
        var offset = 0
        while (offset < 2000) {
            val data = query(context, "getAlbum", Hash.ALBUM, JSONObject().put("uri", "spotify:album:$id")
                .put("locale", "").put("offset", offset).put("limit", 300)).obj("data", "albumUnion") ?: break
            if (info == null) info = data
            val items = data.arr("tracksV2", "items").objects()
            items.forEach { item -> item.optJSONObject("track")?.let { track(it, data) }?.let(tracks::put) }
            offset += items.size
            if (items.isEmpty() || offset >= data.long("tracksV2", "totalCount")) break
        }
        val summary = info?.let(::album) ?: JSONObject()
        return JSONObject().put("type", "album").put("name", summary.optString("name")).put("artists", summary.optString("artists"))
            .put("cover_url", summary.optString("cover_url")).put("track_list", tracks)
    }

    fun playlist(context: Context, id: String): JSONObject {
        val tracks = JSONArray()
        var info: JSONObject? = null
        var offset = 0
        while (offset < 3000) {
            val data = query(context, "fetchPlaylist", Hash.PLAYLIST, JSONObject().put("uri", "spotify:playlist:$id")
                .put("offset", offset).put("limit", 300).put("enableWatchFeedEntrypoint", false)).obj("data", "playlistV2") ?: break
            if (info == null) info = data
            val items = data.arr("content", "items").objects()
            items.forEach { item -> item.obj("itemV2", "data")?.takeIf { it.optString("__typename") != "LocalTrack" }?.let { track(it) }?.let(tracks::put) }
            offset += items.size
            if (items.isEmpty() || offset >= data.long("content", "totalCount")) break
        }
        val summary = info?.let(::playlist) ?: JSONObject()
        return JSONObject().put("type", "playlist").put("name", summary.optString("name")).put("owner", summary.optString("owner"))
            .put("cover_url", summary.optString("cover_url")).put("track_list", tracks)
    }

    /**
     * One request for an artist: name, photo, most played songs and the artists Spotify relates
     * to it. Used by the personal recommendations (cheaper than [artist], which reads the whole
     * discography).
     */
    fun artistPreview(context: Context, id: String): JSONObject {
        val data = query(context, "queryArtistOverview", Hash.ARTIST, JSONObject().put("uri", "spotify:artist:$id").put("locale", ""))
            .obj("data", "artistUnion") ?: JSONObject()
        val top = JSONArray()
        data.arr("discography", "topTracks", "items").objects().forEach { item -> item.optJSONObject("track")?.let { track(it) }?.let(top::put) }
        val related = JSONArray()
        data.arr("relatedContent", "relatedArtists", "items").objects().forEach { item -> artist(item)?.let(related::put) }
        return JSONObject().put("id", id).put("name", data.str("profile", "name"))
            .put("image_url", bestImage(data.obj("visuals", "avatarImage")))
            .put("top_tracks", top).put("related", related)
    }

    fun artist(context: Context, id: String): JSONObject {
        val data = query(context, "queryArtistOverview", Hash.ARTIST, JSONObject().put("uri", "spotify:artist:$id").put("locale", ""))
            .obj("data", "artistUnion") ?: JSONObject()
        val top = JSONArray()
        data.arr("discography", "topTracks", "items").objects().forEach { item -> item.optJSONObject("track")?.let { track(it) }?.let(top::put) }
        val albums = JSONArray()
        var offset = 0
        while (offset < 300) {
            val page = runCatching {
                query(context, "queryArtistDiscographyAll", Hash.DISCOGRAPHY, JSONObject().put("uri", "spotify:artist:$id")
                    .put("offset", offset).put("limit", 50).put("order", "DATE_DESC")).obj("data", "artistUnion", "discography", "all")
            }.onFailure { Log.w(TAG, "Discografía incompleta: ${it.message}") }.getOrNull() ?: break
            val items = page.arr("items").objects()
            items.forEach { item -> item.obj("releases", "items", 0)?.let(::album)?.let(albums::put) }
            offset += items.size
            if (items.isEmpty() || offset >= page.long("totalCount")) break
        }
        val image = bestImage(data.obj("visuals", "avatarImage"))
        return JSONObject().put("type", "artist").put("name", data.str("profile", "name")).put("image_url", image)
            .put("top_tracks", top).put("albums", albums)
    }

    /** Name, artists, album, cover and duration of one song. */
    fun track(context: Context, id: String): JSONObject? =
        query(context, "getTrack", Hash.TRACK, JSONObject().put("uri", "spotify:track:$id")).obj("data", "trackUnion")?.let { track(it) }

    fun normalize(text: String): String = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
