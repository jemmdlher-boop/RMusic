package com.rmusic.player

import com.rmusic.player.connect.RokuCast

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rmusic.player.data.LocalStore
import com.rmusic.player.data.MusicScanner
import com.rmusic.player.data.Lyrics
import com.rmusic.player.data.LyricsRepository
import com.rmusic.player.data.LyricsCache
import com.rmusic.player.data.Playlist
import com.rmusic.player.data.Song
import com.rmusic.player.data.SortMode
import com.rmusic.player.data.CloudSync
import com.rmusic.player.data.RemotePlayback
import com.rmusic.player.engine.NetworkMonitor
import com.rmusic.player.engine.NoConnectionException
import com.rmusic.player.playback.PlayerController
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.Player
import android.os.SystemClock

data class LibraryState(
    val loading: Boolean = false,
    val songs: List<Song> = emptyList(),
    val favorites: Set<Long> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    val playCounts: Map<Long, Int> = emptyMap(),
    val recent: Map<Long, Int> = emptyMap(),
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val playbackError: String? = null,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val sleepTimerEndsAt: Long? = null,
    val lyrics: Lyrics = Lyrics(),
    val lyricsSynchronizing: Boolean = false,
    val manualSongOrder: List<Long> = emptyList(),
    val sort: SortMode = SortMode.TITLE,
    val ascending: Boolean = true
)

/**
 * State that changes while audio advances.  It intentionally lives apart from
 * [LibraryState] so a progress tick does not redraw the whole library.
 */
data class PlaybackProgress(
    val position: Long = 0L,
    val duration: Long = 0L
)

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val store = LocalStore(application)
    private val onlineSongs = com.rmusic.player.data.SavedOnlineSongs(application)
    private val lyricsCache = LyricsCache(application)
    private val _state = MutableStateFlow(LibraryState(favorites = store.favorites(), playlists = store.playlists(), playCounts = store.playCounts(), recent = store.recent(), manualSongOrder = store.manualSongOrder(), sort = store.sortMode(), ascending = store.sortAscending()))
    val state = _state.asStateFlow()
    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress = _playbackProgress.asStateFlow()
    private val player = PlayerController(application) { syncPlayer() }
    /** Exact position of the audio right now (main thread), for keeping the music video in step. */
    fun livePosition(): Long = RokuCast.state.value?.takeIf { casting }?.positionNow() ?: player.position

    // ---------------------------------------------------------------- Roku TV
    // While a TV plays, the player screen, its buttons and the songs the user taps act on the TV
    // (RokuCast); the phone's own player stays paused. See connect/RokuCast.kt.
    internal val castDevice = RokuCast.device
    private val casting: Boolean get() = RokuCast.device.value != null

    /** Sends the current queue to [device] from the current song and position. */
    internal fun castTo(device: RokuCast.Device, done: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val current = _state.value.currentSong
            val queue = player.queue.ifEmpty { listOfNotNull(current) }
            val index = queue.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
            val ok = current != null && RokuCast.play(getApplication(), device, queue, index, player.position)
            if (ok) player.pause()
            done(ok)
        }
    }

    /** Music back on the phone: the TV stops, the phone stays on the same song, paused. */
    fun stopCasting() {
        val tv = RokuCast.state.value
        viewModelScope.launch {
            RokuCast.disconnect(stopTv = true)
            val song = _state.value.currentSong ?: return@launch
            val queue = player.queue
            if (queue.any { it.id == song.id }) {
                player.play(song, queue)
                tv?.let { player.seek(it.positionNow()) }
                player.pause()
            }
            syncPlayer()
        }
    }

    private fun applyCastState(tv: RokuCast.TvState?) {
        if (tv == null || !casting) return
        val song = RokuCast.songFor(tv.id, tv.index) ?: return
        if (lyricsSongId != song.id) loadLyricsFor(song)
        val previous = _state.value
        if (previous.currentSong?.id != song.id || previous.isPlaying != tv.playing) {
            _state.value = previous.copy(currentSong = song, isPlaying = tv.playing, playbackError = null)
        }
        _playbackProgress.value = PlaybackProgress(tv.positionNow(), tv.durationMs.takeIf { it > 0 } ?: song.duration)
    }
    private var startClockSongId: Long? = null
    private var startClockAt = 0L
    private var libraryRefreshJob: kotlinx.coroutines.Job? = null
    private var activeRefresh: kotlinx.coroutines.Job? = null
    private var onlineQueueJob: kotlinx.coroutines.Job? = null
    private var observingLibrary = false
    private var artworkRecoveryJob: kotlinx.coroutines.Job? = null
    /** Some covers of downloaded songs could not be looked for without a connection. */
    private var artworkWaiting = false
    private val libraryObserver: android.database.ContentObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            libraryRefreshJob?.cancel()
            // Several MediaStore notifications are emitted for one completed
            // download. Coalesce them before rescanning the complete library.
            libraryRefreshJob = viewModelScope.launch { delay(1_500); refresh().join() }
        }
    }
    private val lyricsRequests = mutableSetOf<Long>()
    private val lyricsAttempts = mutableMapOf<Long, Long>()
    private val lyricsSlots = Semaphore(2)
    private var lyricsSongId: Long? = null
    @Volatile private var appInForeground = true
    private var cloudSyncJob: kotlinx.coroutines.Job? = null
    private var suppressPlaybackSyncUntil = 0L
    private var lastPublishedSongId: Long? = null
    private var lastPublishedPlaying: Boolean? = null

    init {
        viewModelScope.launch { RokuCast.state.collect { applyCastState(it) } }
        // The connection came back: what the last attempt could not reach is asked for again.
        viewModelScope.launch {
            NetworkMonitor.restored.drop(1).collect {
                val state = _state.value
                if (state.lyrics.unreachable) state.currentSong?.let(::requestLyrics)
                if (artworkWaiting) recoverDownloadArtwork(state.songs)
            }
        }
        // The TV reports every few seconds; the progress bar moves smoothly in between.
        viewModelScope.launch { while (true) { delay(500); if (casting) applyCastState(RokuCast.state.value) } }
        viewModelScope.launch(Dispatchers.IO) { com.rmusic.player.data.LegacyAccountCleanup.run(getApplication()) }
        viewModelScope.launch(Dispatchers.IO) {
            if (CloudSync.pull(store)) {
                val favorites = store.favorites()
                val playlists = store.playlists()
                val recent = store.recent()
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(favorites = favorites, playlists = playlists, recent = recent)
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                syncPlayer()
                checkSleepTimer()
                delay(
                    when {
                        // Progress only drives the slider and synchronized text.
                        // Updating it twice a second remains responsive while
                        // reducing binder reads and Compose invalidations.
                        _state.value.isPlaying && appInForeground -> 500L
                        _state.value.isPlaying -> 1_000L
                        else -> 2_000L
                    }
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                CloudSync.pollPlayback(store)?.let { remote -> withContext(Dispatchers.Main) { applyRemotePlayback(remote) } }
                delay(1_500L)
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (inForeground) syncPlayer()
    }

    fun refresh(): kotlinx.coroutines.Job {
        activeRefresh?.takeIf { it.isActive }?.let { return it }
        return viewModelScope.launch {
            if (!observingLibrary) {
                observingLibrary = runCatching {
                    getApplication<Application>().contentResolver.registerContentObserver(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, libraryObserver)
                    true
                }.getOrDefault(false)
            }
            // Keep the current list on screen during background rescans. The
            // loading state is only needed while the first library is found.
            if (_state.value.songs.isEmpty()) {
                _state.value = _state.value.copy(loading = true)
            }
            val songs = withContext(Dispatchers.IO) {
                (runCatching { MusicScanner.scan(getApplication()) }.getOrDefault(emptyList()) + onlineSongs.savedSongs()).distinctBy { it.id }
            }
            val previous = _state.value
            if (previous.songs != songs || previous.loading) {
                _state.value = previous.copy(songs = songs, loading = false)
            }
            recoverDownloadArtwork(songs)
        }.also { activeRefresh = it }
    }

    private fun recoverDownloadArtwork(songs: List<Song>) {
        if (artworkRecoveryJob?.isActive == true) return
        artworkRecoveryJob = viewModelScope.launch {
            var online = true
            // Recovering a library can find many downloaded covers. Do all IO
            // first, then publish one state change instead of redrawing every
            // list once per recovered image.
            val recoveredById = withContext(Dispatchers.IO) {
                buildMap<Long, android.net.Uri> {
                    val context = getApplication<Application>()
                    for (song in songs) {
                        // MusicScanner already knows the download folder. Avoid one
                        // MediaStore query and one input stream for every local song.
                        if (!song.isRMusicDownload ||
                            DownloadArtwork.cached(context, song.title, song.artist, song.album) != null
                        ) continue
                        val recovered = try {
                            DownloadArtwork.recover(context, song, online)
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (_: NoConnectionException) {
                            // The rest of the songs only look inside their own file.
                            online = false
                            null
                        } catch (_: Exception) {
                            null
                        }
                        if (recovered != null) put(song.id, recovered)
                    }
                }
            }
            artworkWaiting = !online
            if (recoveredById.isEmpty()) return@launch
            val previous = _state.value
            _state.value = previous.copy(
                songs = previous.songs.map { song ->
                    recoveredById[song.id]?.let { song.copy(artworkUri = it) } ?: song
                },
                currentSong = previous.currentSong?.let { song ->
                    recoveredById[song.id]?.let { song.copy(artworkUri = it) } ?: song
                }
            )
        }
    }
    fun play(song: Song, queue: List<Song> = _state.value.songs) {
        RokuCast.device.value?.let { tv ->
            // On the TV: catalog songs and the ones stored on the phone alike.
            val index = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
            _state.value = _state.value.copy(currentSong = song, isPlaying = true, playbackError = null)
            viewModelScope.launch { RokuCast.play(getApplication(), tv, queue, index) }
            return
        }
        // Begin resolving the online source before artwork, lyrics and screen
        // state are refreshed. PlayerController reuses this same cache session.
        if (song.uri.scheme == "rmusic-online")
            com.rmusic.player.playback.OnlineQueue.startPlayback(getApplication<Application>(), song.uri)
        startClockSongId = song.id
        startClockAt = SystemClock.elapsedRealtime()
        val savedLyrics = lyricsCache.load(song.id)
        lyricsSongId = song.id
        _playbackProgress.value = PlaybackProgress()
        _state.value = _state.value.copy(
            currentSong = song,
            playbackError = null,
            isPlaying = true,
            lyricsSynchronizing = false,
            lyrics = savedLyrics ?: Lyrics(message = "Buscando letra...")
        )
        player.play(song, queue)
        viewModelScope.launch(Dispatchers.IO) {
            store.increment(song.id)
            val counts = store.playCounts()
            val recent = store.recent()
            withContext(Dispatchers.Main) { _state.value = _state.value.copy(playCounts = counts, recent = recent) }
            scheduleCloudSync()
        }
        requestLyrics(song)
    }

    /** Builds a remote album or playlist away from Compose's main thread. */
    fun playOnlineCollection(source: String, track: org.json.JSONObject, tracks: List<org.json.JSONObject>) {
        onlineQueueJob?.cancel()
        val localSongs = _state.value.songs
        onlineQueueJob = viewModelScope.launch {
            val selection = withContext(Dispatchers.Default) {
                // Resolve the selected stream while the rest of a large album or
                // playlist is matched against local files. The cache deduplicates
                // the later start from PlayerController.
                if (DownloadDuplicates.localSong(track, localSongs) == null) {
                    val selected = com.rmusic.player.playback.OnlineQueue.song(source, track)
                    com.rmusic.player.playback.OnlineQueue.startPlayback(getApplication<Application>(), selected.uri)
                }
                val localMatches = DownloadDuplicates.localQueue(tracks, localSongs)
                val queue = tracks.mapIndexed { index, item ->
                    localMatches[index] ?: com.rmusic.player.playback.OnlineQueue.song(source, item)
                }
                val index = tracks.indexOfFirst { it.optString("id") == track.optString("id") }.coerceAtLeast(0)
                queue.getOrNull(index) to queue
            }
            selection.first?.let { selectedSong -> play(selectedSong, selection.second) }
        }
    }

    fun togglePlayback() {
        if (!casting) return player.toggle()
        val playing = RokuCast.state.value?.playing == true
        viewModelScope.launch { RokuCast.command(if (playing) "pause" else "resume") }
    }
    fun next() { if (casting) viewModelScope.launch { RokuCast.command("next") } else player.next() }
    fun previous() { if (casting) viewModelScope.launch { RokuCast.command("previous") } else player.previous() }
    fun seek(value: Long) { if (casting) viewModelScope.launch { RokuCast.command("seek", value) } else player.seek(value) }
    fun toggleShuffle() = player.toggleShuffle()
    fun cycleRepeatMode() = player.cycleRepeatMode()
    fun setSleepTimer(minutes: Int?) {
        _state.value = _state.value.copy(sleepTimerEndsAt = minutes?.let { SystemClock.elapsedRealtime() + it * 60_000L })
    }
    fun toggleFavorite(id: Long) {
        val updated = _state.value.favorites.toMutableSet().apply { if (!add(id)) remove(id) }
        _state.value = _state.value.copy(favorites = updated); store.saveFavorites(updated)
        (_state.value.songs.firstOrNull { it.id == id } ?: _state.value.currentSong?.takeIf { it.id == id })?.let { song ->
            viewModelScope.launch(Dispatchers.IO) { com.rmusic.player.data.TasteProfile.recordFavorite(getApplication(), song.artist, id in updated) }
        }
        // An online song marked as favorite is kept like one in a playlist, so Favoritos shows it.
        if (id in updated && _state.value.songs.none { it.id == id }) {
            val song = _state.value.currentSong?.takeIf { it.id == id } ?: player.queue.firstOrNull { it.id == id }
            if (song != null && song.uri.scheme == "rmusic-online") {
                _state.value = _state.value.copy(songs = _state.value.songs + song)
                viewModelScope.launch(Dispatchers.IO) { onlineSongs.rememberSong(song) }
            }
        }
        scheduleCloudSync()
    }
    fun setSort(sort: SortMode) {
        val next = if (_state.value.sort == sort && sort != SortMode.MANUAL)
            _state.value.copy(ascending = !_state.value.ascending)
        else _state.value.copy(sort = sort, ascending = true)
        _state.value = next
        store.saveSort(next.sort, next.ascending)
    }
    fun moveSong(songId: Long, direction: Int) {
        val current = _state.value
        val available = current.songs.sortedBy { it.title.lowercase() }.map { it.id }
        val availableSet = available.toSet()
        val savedSet = current.manualSongOrder.toSet()
        val ids = (current.manualSongOrder.filter { it in availableSet } + available.filterNot { it in savedSet }).toMutableList()
        val index = ids.indexOf(songId)
        val other = index + direction
        if (index < 0 || other !in ids.indices) return
        val moved = ids[index]
        ids[index] = ids[other]
        ids[other] = moved
        _state.value = current.copy(manualSongOrder = ids, sort = SortMode.MANUAL, ascending = true)
        store.saveManualSongOrder(ids)
        store.saveSort(SortMode.MANUAL, true)
    }
    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        val updated = _state.value.playlists + Playlist(System.currentTimeMillis(), name.trim(), emptyList())
        savePlaylists(updated)
    }
    fun deletePlaylist(id: Long) = savePlaylists(_state.value.playlists.filterNot { it.id == id })
    fun duplicatePlaylist(id: Long) {
        val original = _state.value.playlists.firstOrNull { it.id == id } ?: return
        savePlaylists(_state.value.playlists + original.copy(id = System.currentTimeMillis(), name = "${original.name} (copia)"))
    }
    fun renamePlaylist(id: Long, name: String) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        savePlaylists(_state.value.playlists.map { playlist ->
            if (playlist.id == id) playlist.copy(name = cleanName) else playlist
        })
    }
    fun addToPlaylist(playlistId: Long, songId: Long) = savePlaylists(_state.value.playlists.map { playlist ->
        if (playlist.id == playlistId && songId !in playlist.songIds) playlist.copy(songIds = playlist.songIds + songId) else playlist
    })
    fun removeFromPlaylist(playlistId: Long, songId: Long) = savePlaylists(_state.value.playlists.map { playlist ->
        if (playlist.id == playlistId) playlist.copy(songIds = playlist.songIds - songId) else playlist
    })
    fun removeFromPlaylist(playlistId: Long, songIds: Set<Long>) = savePlaylists(_state.value.playlists.map { playlist ->
        if (playlist.id == playlistId) playlist.copy(songIds = playlist.songIds.filterNot(songIds::contains)) else playlist
    })
    fun reorderPlaylist(playlistId: Long, ids: List<Long>) = savePlaylists(_state.value.playlists.map { if (it.id == playlistId) it.copy(songIds = ids) else it })
    fun movePlaylistSong(playlistId: Long, songId: Long, direction: Int) {
        val playlist = _state.value.playlists.firstOrNull { it.id == playlistId } ?: return
        val ids = playlist.songIds.toMutableList()
        val visibleIds = _state.value.songs.map { it.id }.toSet()
        val visibleOrder = ids.filter { it in visibleIds }
        val visibleIndex = visibleOrder.indexOf(songId)
        if (visibleIndex < 0) return
        val nextId = visibleOrder.getOrNull(visibleIndex + direction) ?: return
        val index = ids.indexOf(songId)
        val other = ids.indexOf(nextId)
        if (index < 0 || other !in ids.indices) return
        val moved = ids[index]
        ids[index] = ids[other]
        ids[other] = moved
        reorderPlaylist(playlistId, ids)
    }
    private fun savePlaylists(items: List<Playlist>) {
        _state.value.currentSong?.takeIf { song -> items.any { song.id in it.songIds } }?.let { song ->
            viewModelScope.launch(Dispatchers.IO) { onlineSongs.rememberSong(song) }
            if (_state.value.songs.none { it.id == song.id }) _state.value = _state.value.copy(songs = _state.value.songs + song)
        }
        _state.value = _state.value.copy(playlists = items)
        store.savePlaylists(items)
        scheduleCloudSync()
    }
    private fun scheduleCloudSync() {
        cloudSyncJob?.cancel()
        cloudSyncJob = viewModelScope.launch(Dispatchers.IO) {
            delay(900)
            CloudSync.push(store)
        }
    }
    private fun reportStartTime(song: Song) {
        val elapsed = SystemClock.elapsedRealtime() - startClockAt
        startClockSongId = null
        val origin = com.rmusic.player.playback.PlaybackDiagnostics.describe(song.uri) ?: return
        val text = "Sonó en %.1f s · %s".format(java.util.Locale.getDefault(), elapsed / 1000.0, origin)
        android.util.Log.i("RMusicOnline", text)
    }

    // The song being listened to, for the taste profile: how much of it played before it changed.
    private var tasteSong: Song? = null
    private var tasteHeard = 0.0
    private var tastePlayed = false

    /** Learns from listening (data/TasteProfile.kt): heard to the end adds, skipped early takes a little. */
    private fun noteTaste(current: Song, position: Long, duration: Long, playing: Boolean) {
        if (tasteSong?.id != current.id) {
            val previous = tasteSong
            val heard = tasteHeard
            if (previous != null && tastePlayed) viewModelScope.launch(Dispatchers.IO) {
                com.rmusic.player.data.TasteProfile.recordListen(getApplication(), previous.artist, heard)
            }
            tasteSong = current; tasteHeard = 0.0; tastePlayed = false
        }
        if (playing) tastePlayed = true
        if (duration > 0) tasteHeard = maxOf(tasteHeard, (position.toDouble() / duration).coerceIn(0.0, 1.0))
    }

    private fun syncPlayer() {
        // While a TV plays, the screen follows the TV, not the paused phone player.
        if (casting) return
        val previous = _state.value
        val current = player.currentSong ?: previous.currentSong ?: return
        if (lyricsSongId != current.id) loadLyricsFor(current)
        val position = player.position.coerceAtLeast(0L)
        val duration = player.duration.coerceAtLeast(0L)
        val isPlaying = player.isPlaying
        noteTaste(current, position, duration, isPlaying)
        if (isPlaying && startClockSongId == current.id) reportStartTime(current)
        val shuffleEnabled = player.shuffleEnabled
        val repeatMode = player.repeatMode
        val progress = PlaybackProgress(position, duration)
        if (_playbackProgress.value != progress) _playbackProgress.value = progress
        if (previous.currentSong?.id != current.id ||
            previous.isPlaying != isPlaying ||
            previous.shuffleEnabled != shuffleEnabled ||
            previous.repeatMode != repeatMode || previous.playbackError != player.playbackError
        ) {
            _state.value = _state.value.copy(
                currentSong = current,
                playbackError = player.playbackError,
                isPlaying = isPlaying,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode
            )
        }
        if (SystemClock.elapsedRealtime() >= suppressPlaybackSyncUntil &&
            (lastPublishedSongId != current.id || lastPublishedPlaying != isPlaying)) {
            lastPublishedSongId = current.id
            lastPublishedPlaying = isPlaying
            viewModelScope.launch(Dispatchers.IO) { CloudSync.publishPlayback(store, current, isPlaying, position) }
        }
    }

    private fun applyRemotePlayback(remote: RemotePlayback) {
        val title = remote.track.optString("name").ifBlank { remote.track.optString("title") }
        val artist = remote.track.optString("artists").ifBlank { remote.track.optString("artist") }
        if (title.isBlank()) return
        fun normalized(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        val current = _state.value.currentSong
        suppressPlaybackSyncUntil = SystemClock.elapsedRealtime() + 5_000L
        if (current == null || normalized(current.title) != normalized(title) || normalized(current.artist) != normalized(artist)) {
            viewModelScope.launch {
                val selected = withContext(Dispatchers.IO) {
                    _state.value.songs.firstOrNull { normalized(it.title) == normalized(title) && normalized(it.artist) == normalized(artist) }
                        ?: com.rmusic.player.engine.MusicEngine.findTrack(getApplication<Application>(), title, artist)?.let { track ->
                            com.rmusic.player.playback.OnlineQueue.song(com.rmusic.player.engine.MusicEngine.SOURCE, track)
                        }
                } ?: return@launch
                play(selected, listOf(selected))
                delay(900L)
                if (remote.positionMs > 0L) seek(remote.positionMs)
                if (!remote.playing && player.isPlaying) player.toggle()
            }
        } else {
            if (remote.positionMs > 0L && kotlin.math.abs(player.position - remote.positionMs) > 5_000L) seek(remote.positionMs)
            if (remote.playing != player.isPlaying) player.toggle()
        }
    }
    private fun checkSleepTimer() {
        val end = _state.value.sleepTimerEndsAt ?: return
        if (SystemClock.elapsedRealtime() >= end) {
            player.pause()
            _state.value = _state.value.copy(sleepTimerEndsAt = null, isPlaying = false)
        }
    }
    private fun loadLyricsFor(song: Song) {
        lyricsSongId = song.id
        val saved = lyricsCache.load(song.id)
        _state.value = _state.value.copy(
            lyricsSynchronizing = false,
            lyrics = saved ?: Lyrics(message = "Buscando letra...")
        )
        requestLyrics(song)
    }
    private fun requestLyrics(song: Song) {
        if (!settingsPreferences(getApplication()).getBoolean("automatic_lyrics", true)) return
        val now = System.currentTimeMillis()
        if (now - (lyricsAttempts[song.id] ?: 0L) < 60 * 60 * 1000L || !lyricsRequests.add(song.id)) return
        viewModelScope.launch {
            try {
                lyricsSlots.withPermit {
                    if (!settingsPreferences(getApplication()).getBoolean("automatic_lyrics", true)) return@withPermit
                    val saved = withContext(Dispatchers.IO) { lyricsCache.load(song.id) }
                    if (saved?.lines?.isNotEmpty() == true) return@withPermit
                    lyricsAttempts[song.id] = System.currentTimeMillis()
                    val found = withContext(Dispatchers.IO) { LyricsRepository.findOnline(song) }
                    // Without an answer the hour of waiting does not count.
                    if (found.unreachable) lyricsAttempts.remove(song.id)
                    val result = if (found.lines.isNotEmpty() || found.plain.isNotBlank()) found else saved ?: found
                    withContext(Dispatchers.IO) { lyricsCache.save(song.id, result) }
                    if (lyricsSongId == song.id) {
                        _state.value = _state.value.copy(lyrics = result)
                    }
                }
            } finally { lyricsRequests.remove(song.id) }
        }
    }

    /** User-triggered retry for a cached plain lyric. This always looks for timing data. */
    fun synchronizeLyrics(song: Song) {
        if (lyricsRequests.contains(song.id)) return
        lyricsRequests.add(song.id)
        lyricsAttempts.remove(song.id)
        if (lyricsSongId == song.id) {
            _state.value = _state.value.copy(lyricsSynchronizing = true)
        }
        viewModelScope.launch {
            try {
                lyricsSlots.withPermit {
                    val found = withContext(Dispatchers.IO) { LyricsRepository.findOnline(song) }
                    val synchronized = found.takeIf { it.lines.isNotEmpty() }
                    if (synchronized != null) {
                        withContext(Dispatchers.IO) { lyricsCache.save(song.id, synchronized) }
                        if (lyricsSongId == song.id) _state.value = _state.value.copy(lyrics = synchronized)
                    } else if (lyricsSongId == song.id) {
                        _state.value = _state.value.copy(
                            lyrics = _state.value.lyrics.copy(message = when {
                                !found.unreachable -> "No hay letra sincronizada disponible para esta canción."
                                NetworkMonitor.connected -> "El servicio de letras no responde. Inténtalo en unos minutos."
                                NetworkMonitor.offline -> "Sin conexión. Inténtalo cuando vuelva."
                                else -> "La red todavía no responde. Inténtalo en un momento."
                            })
                        )
                    }
                }
            } finally {
                lyricsRequests.remove(song.id)
                if (lyricsSongId == song.id) _state.value = _state.value.copy(lyricsSynchronizing = false)
            }
        }
    }
    override fun onCleared() {
        if (observingLibrary) getApplication<Application>().contentResolver.unregisterContentObserver(libraryObserver)
        player.release()
        super.onCleared()
    }
}
