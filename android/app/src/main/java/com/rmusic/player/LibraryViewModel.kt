package com.rmusic.player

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
import com.rmusic.player.data.AccountCloud
import com.rmusic.player.data.AccountLibrary
import com.rmusic.player.playback.PlayerController
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val weeklyPlayCounts: Map<Long, Int> = emptyMap(),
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
    private val accountLibrary = AccountLibrary(application, store)
    private var accountSyncRunning = false
    private val _accountStatus = MutableStateFlow("")
    val accountStatus = _accountStatus.asStateFlow()
    private val lyricsCache = LyricsCache(application)
    private val _state = MutableStateFlow(LibraryState(favorites = store.favorites(), playlists = store.playlists(), playCounts = store.playCounts(), recent = store.recent(), weeklyPlayCounts = store.weeklyPlayCounts(), manualSongOrder = store.manualSongOrder(), sort = store.sortMode(), ascending = store.sortAscending()))
    val state = _state.asStateFlow()
    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress = _playbackProgress.asStateFlow()
    private val player = PlayerController(application) { syncPlayer() }
    private var libraryRefreshJob: kotlinx.coroutines.Job? = null
    private var activeRefresh: kotlinx.coroutines.Job? = null
    private var onlineQueueJob: kotlinx.coroutines.Job? = null
    private var observingLibrary = false
    private var artworkRecoveryJob: kotlinx.coroutines.Job? = null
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
    private var lastListeningSecond = SystemClock.elapsedRealtime() / 1000L
    @Volatile private var appInForeground = true
    private var pendingListeningSeconds = 0L
    private var cloudSyncJob: kotlinx.coroutines.Job? = null
    private var suppressPlaybackSyncUntil = 0L
    private var lastPublishedSongId: Long? = null
    private var lastPublishedPlaying: Boolean? = null

    init {
        viewModelScope.launch {
            while (isActive) {
                syncAccountLibrary()
                delay(20_000L)
            }
        }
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
                trackListeningTime()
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
        if (inForeground) syncPlayer() else flushListeningTime()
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
                (runCatching { MusicScanner.scan(getApplication()) }.getOrDefault(emptyList()) + accountLibrary.savedSongs()).distinctBy { it.id }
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
                            DownloadArtwork.recover(context, song)
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                        if (recovered != null) put(song.id, recovered)
                    }
                }
            }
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
        // Begin resolving the online source before artwork, lyrics and screen
        // state are refreshed. PlayerController reuses this same cache session.
        if (song.uri.scheme == "rmusic-online")
            com.rmusic.player.playback.OnlineQueue.startPlayback(getApplication<Application>(), song.uri)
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
            val weekly = store.weeklyPlayCounts()
            withContext(Dispatchers.Main) { _state.value = _state.value.copy(playCounts = counts, recent = recent, weeklyPlayCounts = weekly) }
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

    fun togglePlayback() = player.toggle()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seek(value: Long) = player.seek(value)
    fun toggleShuffle() = player.toggleShuffle()
    fun cycleRepeatMode() = player.cycleRepeatMode()
    fun setSleepTimer(minutes: Int?) {
        _state.value = _state.value.copy(sleepTimerEndsAt = minutes?.let { SystemClock.elapsedRealtime() + it * 60_000L })
    }
    fun toggleFavorite(id: Long) {
        val updated = _state.value.favorites.toMutableSet().apply { if (!add(id)) remove(id) }
        _state.value = _state.value.copy(favorites = updated); store.saveFavorites(updated)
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
            viewModelScope.launch(Dispatchers.IO) { accountLibrary.rememberSong(song) }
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
            withContext(Dispatchers.Main) { syncAccountLibrary() }
        }
    }
    fun syncAccountLibrary() {
        if (accountSyncRunning || _state.value.loading || !AccountCloud.connected(getApplication())) return
        accountSyncRunning = true
        val snapshot = _state.value
        val account = store.syncAccountKey()
        viewModelScope.launch {
            try {
                val incoming = withContext(Dispatchers.IO) { accountLibrary.exchange(snapshot.songs, snapshot.playlists) }
                // A network response cannot replace edits made while it was loading.
                if (store.syncAccountKey() == account && _state.value.playlists == snapshot.playlists) {
                    withContext(Dispatchers.IO) { accountLibrary.accept(incoming) }
                    if (store.syncAccountKey() == account && _state.value.playlists == snapshot.playlists) {
                        store.savePlaylists(incoming.playlists)
                        _state.value = _state.value.copy(
                            songs = (_state.value.songs + incoming.songs).distinctBy { it.id },
                            playlists = incoming.playlists)
                    }
                    _accountStatus.value = if (incoming.record.optInt("conflicts") > 0)
                        "Sincronizada. Los cambios simultáneos se conservaron como copias."
                    else "Playlists sincronizadas con tu cuenta."
                }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) { _accountStatus.value = error.message ?: "No se pudo sincronizar. Tus playlists locales se conservan." }
            finally { accountSyncRunning = false }
        }
    }
    private fun syncPlayer() {
        val previous = _state.value
        val current = player.currentSong ?: previous.currentSong ?: return
        if (lyricsSongId != current.id) loadLyricsFor(current)
        val position = player.position.coerceAtLeast(0L)
        val duration = player.duration.coerceAtLeast(0L)
        val isPlaying = player.isPlaying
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
                        ?: ExtensionRuntime.findTrack(getApplication<Application>(), title, artist)?.let { (source, track) ->
                            com.rmusic.player.playback.OnlineQueue.song(source, track)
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
    private fun trackListeningTime() {
        val nowSecond = SystemClock.elapsedRealtime() / 1000L
        if (_state.value.isPlaying && nowSecond > lastListeningSecond) {
            val elapsed = nowSecond - lastListeningSecond
            lastListeningSecond = nowSecond
            pendingListeningSeconds += elapsed
            if (pendingListeningSeconds >= 30L) flushListeningTime()
        } else if (!_state.value.isPlaying) {
            lastListeningSecond = nowSecond
            flushListeningTime()
        }
    }

    private fun flushListeningTime() {
        val seconds = pendingListeningSeconds
        if (seconds <= 0L) return
        pendingListeningSeconds = 0L
        store.addWeeklyListeningSeconds(seconds)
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
                    val found = withContext(Dispatchers.IO) {
                        val local = LyricsRepository.find(song)
                        if (local.lines.isNotEmpty()) local else runCatching { ExtensionRuntime.lyrics(getApplication(), song) }.getOrNull() ?: local
                    }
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
                    val synchronized = withContext(Dispatchers.IO) {
                        val extension = runCatching { ExtensionRuntime.lyrics(getApplication(), song) }.getOrNull()
                        if (extension?.lines?.isNotEmpty() == true) extension
                        else LyricsRepository.find(song).takeIf { it.lines.isNotEmpty() }
                    }
                    if (synchronized != null) {
                        withContext(Dispatchers.IO) { lyricsCache.save(song.id, synchronized) }
                        if (lyricsSongId == song.id) _state.value = _state.value.copy(lyrics = synchronized)
                    } else if (lyricsSongId == song.id) {
                        _state.value = _state.value.copy(
                            lyrics = _state.value.lyrics.copy(message = "No hay letra sincronizada disponible para esta canción.")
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
        flushListeningTime()
        if (observingLibrary) getApplication<Application>().contentResolver.unregisterContentObserver(libraryObserver)
        player.release()
        super.onCleared()
    }
}
