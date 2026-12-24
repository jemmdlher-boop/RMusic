@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material.ExperimentalMaterialApi::class)

package com.rmusic.player

import kotlin.math.roundToInt

import androidx.compose.ui.layout.layout

import androidx.compose.animation.core.animateDpAsState

import androidx.compose.ui.semantics.contentDescription

import androidx.compose.ui.semantics.semantics

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.rmusic.player.data.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private var playbackUiActive = false

    fun applyRefreshPreference(playbackActive: Boolean) {
        playbackUiActive = playbackActive
        val screen = window.decorView.display ?: return
        val mode = screen.mode
        val rate = if (playbackActive && settingsPreferences(this).getBoolean("high_refresh", true)) screen.supportedModes
            .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight && it.refreshRate >= 89.5f }
            .minByOrNull { it.refreshRate }?.refreshRate ?: 0f else 0f
        window.attributes = window.attributes.apply { preferredRefreshRate = rate }
    }
    override fun onStart() {
        super.onStart()
        // Android can block the network of an app in the background: what failed there is tried again now.
        com.rmusic.player.engine.NetworkMonitor.recheck()
    }
    override fun onStop() {
        super.onStop()
        com.rmusic.player.engine.NetworkMonitor.background()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyRefreshPreference(playbackUiActive)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Start the engine and the first Home request before anything else. Both run on background
        // threads, so the first frame never waits for them and they overlap with the UI set-up.
        com.rmusic.player.engine.MusicEngine.warmUp(applicationContext)
        // A recreation (rotation, theme change) keeps its ViewModel and its Home data, and the
        // first-run welcome screen shows no Home yet, so only a regular launch asks for the feed.
        if (savedInstanceState == null) {
            com.rmusic.player.engine.MusicEngine.prefetchHomeFeed(applicationContext)
        }
        super.onCreate(savedInstanceState)
        com.rmusic.player.connect.LocalConnectServer.start(applicationContext)
        // The opening animation plays on a cold start only, over the app that loads underneath.
        val coldStart = savedInstanceState == null
        setContent {
            var intro by rememberSaveable { mutableStateOf(coldStart) }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                RMusicApp()
                if (intro) IntroSplash { intro = false }
                // Aviso de nueva versión: una consulta HTTPS por arranque, tras la animación inicial.
                com.rmusic.player.update.UpdateGate(enabled = coldStart && !intro)
            }
        }
    }
}

private enum class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val activeIcon: androidx.compose.ui.graphics.vector.ImageVector) {
    HOME("Inicio", Icons.Outlined.Home, Icons.Filled.Home),
    SEARCH("Buscar", Icons.Outlined.Search, Icons.Filled.Search),
    LIBRARY("Biblioteca", Icons.Outlined.LibraryMusic, Icons.Filled.LibraryMusic),
    DOWNLOADS("Descargas", Icons.Outlined.Download, Icons.Filled.Download)
}
private enum class PlaylistSort(val label: String) {
    MANUAL("Manual"), TITLE("Título"), ALBUM("Álbum"), RECENT("Escuchadas recientemente")
}


@Composable
fun RMusicApp() {
    RMusicContent()
}

@Composable
private fun RMusicContent(vm: LibraryViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.setAppInForeground(true)
                Lifecycle.Event.ON_STOP -> vm.setAppInForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.setAppInForeground(false)
        }
    }
    val appSettings = rememberRMusicSettings()
    LaunchedEffect(appSettings.highRefresh, state.isPlaying) { (context as? MainActivity)?.applyRefreshPreference(state.isPlaying) }
    val preferences = remember { context.getSharedPreferences("rmusic_onboarding", android.content.Context.MODE_PRIVATE) }
    var permissionAsked by remember { mutableStateOf(preferences.getBoolean("permission_asked", false)) }
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionAsked = true
        preferences.edit().putBoolean("permission_asked", true).apply()
        if (it) vm.refresh()
    }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) vm.refresh()
    }
    val permanentlyDelete: (List<Song>) -> Unit = { songs ->
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val request = MediaStore.createDeleteRequest(context.contentResolver, songs.map { it.uri }.distinct())
                deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                songs.forEach { context.contentResolver.delete(it.uri, null, null) }
                vm.refresh()
            }
        }.onFailure {
            vm.refresh()
            android.widget.Toast.makeText(context, "No se pudieron eliminar todas las canciones. Revisa los permisos.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) vm.refresh()
        else if (!permissionAsked) launcher.launch(permission)
    }
    var ambientBackground by remember(context) { mutableStateOf(AmbientBackgroundStore.read(context)) }
    val pcAccent = Color(0xFF6D8DFF)
    val fallbackAccent = state.currentSong?.let(::songColor) ?: pcAccent
    // Counts the reconnections: a cover or a video that failed without a connection is asked for again.
    val network by com.rmusic.player.engine.NetworkMonitor.restored.collectAsStateWithLifecycle()
    LaunchedEffect(state.currentSong?.artworkUri, appSettings.dynamicColor, appSettings.blur, network) {
        val artwork = state.currentSong?.artworkUri ?: return@LaunchedEffect
        if (!appSettings.dynamicColor && !appSettings.blur) return@LaunchedEffect
        if (ambientBackground?.source == artwork.toString() && ambientBackground?.artwork != null) return@LaunchedEffect
        AmbientBackgroundStore.capture(context, artwork)?.let { ambientBackground = it }
    }
    val accent by animateColorAsState(
        targetValue = if (appSettings.dynamicColor) ambientBackground?.let { Color(it.accent) } ?: fallbackAccent else pcAccent,
        animationSpec = tween(durationMillis = 700),
        label = "color de portada"
    )
    // Keep artwork-driven accents, but anchor the app in the same deep navy
    // palette as the PC player instead of turning the entire screen red/purple.
    val background = androidx.compose.ui.graphics.lerp(Color(0xFF080C18), shade(accent, .10f), .20f)
    val surface = androidx.compose.ui.graphics.lerp(background, Color.White, .085f)
    MaterialTheme(colorScheme = darkColorScheme(primary = accent, onPrimary = Color.Black, secondary = accent, tertiary = accent,
        primaryContainer = shade(accent, .25f), onPrimaryContainer = Color.White,
        background = background, onBackground = Color.White, surface = surface.copy(alpha = .34f), onSurface = Color.White,
        surfaceVariant = surface.copy(alpha = .26f), onSurfaceVariant = Color.White.copy(.68f),
        surfaceContainer = surface.copy(alpha = .34f), surfaceContainerHigh = surface.copy(alpha = .42f), surfaceContainerHighest = surface.copy(alpha = .50f),
        surfaceContainerLow = background.copy(alpha = .34f), surfaceContainerLowest = background.copy(alpha = .26f)),
        shapes = Shapes(small = RoundedCornerShape(20.dp), medium = RMusicStyle.card, large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(32.dp))) {
        CompositionLocalProvider(LocalContentColor provides Color.White, LocalRMusicSettings provides appSettings,
            LocalAmbientArtwork provides (ambientBackground?.artwork ?: state.currentSong?.artworkUri)) {
            AppShell(state, vm, accent, permissionAsked, { launcher.launch(permission) }, permanentlyDelete)
        }
    }
}

@Composable
private fun AppShell(state: LibraryState, vm: LibraryViewModel, accent: Color, permissionAsked: Boolean, requestPermission: () -> Unit, permanentlyDelete: (List<Song>) -> Unit) {
    val context = LocalContext.current
    val searchVm: ExtensionMusicViewModel = viewModel()
    val onlineVm: OnlineMusicViewModel = viewModel()
    var pickArtists by remember { mutableStateOf(!com.rmusic.player.data.TasteProfile.onboarded(context)) }
    val jobs by searchVm.jobs.collectAsStateWithLifecycle()
    val activeDownloads = jobs.count { !it.state.isFinished }
    var showSettings by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var fullPlayer by remember { mutableStateOf(false) }
    var openPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var localAlbumRequest by remember { mutableStateOf<AlbumGroup?>(null) }
    BackHandler(fullPlayer || openPlaylist != null) {
        if (fullPlayer) fullPlayer = false else openPlaylist = null
    }
    // Back from any secondary tab returns to Inicio; from Inicio it keeps playback alive.
    BackHandler(!fullPlayer && openPlaylist == null && !showSettings && tab != Tab.HOME) { tab = Tab.HOME }
    BackHandler(!fullPlayer && openPlaylist == null && !showSettings && tab == Tab.HOME && state.currentSong != null) {
        (context as? android.app.Activity)?.moveTaskToBack(true)
    }
    val backgroundScale = animateFloatAsState(if (fullPlayer || openPlaylist != null) .975f else 1f, tween(320), label = "profundidad fondo")
    val playbackNotice = remember { SnackbarHostState() }
    LaunchedEffect(state.playbackError) {
        state.playbackError?.let { playbackNotice.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Long) }
    }
    fun select(next: Tab) {
        if (next != Tab.LIBRARY) localAlbumRequest = null
        tab = next
    }
    // Navigation and mini player shrink while the user just listens (Ajustes > Apariencia).
    val chrome = rememberAdaptiveChrome(LocalRMusicSettings.current.adaptiveBars && !fullPlayer && !showSettings && openPlaylist == null)
    SharedTransitionLayout {
    RMusicBackground {
        Scaffold(modifier = Modifier.watchTouches(chrome).graphicsLayer { scaleX = backgroundScale.value; scaleY = backgroundScale.value }, containerColor = Color.Transparent, bottomBar = {
            Column(Modifier.navigationBarsPadding()) {
                AnimatedVisibility(visible = !fullPlayer, enter = fadeIn(tween(400)), exit = fadeOut(tween(400))) {
                    val miniVisibility = this
                    state.currentSong?.let { song ->
                        MiniPlayer(song, state, vm, accent, chrome.level, { fullPlayer = true }, vm::togglePlayback, vm::previous, vm::next,
                            Modifier.sharedElement(rememberSharedContentState("artwork-${song.id}"), miniVisibility, boundsTransform = { _, _ -> tween(450) }))
                    }
                }
                BottomBar(tab, accent, activeDownloads, chrome.level, ::select)
            }
        }) { padding ->
            AnimatedContent(
                targetState = tab,
                // El contenido continúa detrás de los laterales de los controles flotantes.
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
                transitionSpec = { Motion.sharedAxisX(targetState.ordinal > initialState.ordinal) },
                label = "secciones"
            ) { current ->
                when (current) {
                    Tab.HOME -> OnlineHomeScreen(state, vm, searchVm, onlineVm, { showSettings = true }, { query ->
                        searchVm.query.value = query
                        searchVm.search(query)
                        select(Tab.SEARCH)
                    }, { item -> searchVm.openFromHome(item); select(Tab.SEARCH) }, Modifier,
                        { openPlaylist = it }, { album -> localAlbumRequest = album; select(Tab.LIBRARY) })
                    Tab.SEARCH -> ExtensionMusicScreen(vm = searchVm, close = { select(Tab.HOME) }, play = { provider, track, tracks ->
                        vm.playOnlineCollection(provider, track, tracks)
                    })
                    Tab.LIBRARY -> LibraryScreen(state, vm, localAlbumRequest, { openPlaylist = it }, { showSettings = true }, permanentlyDelete)
                    Tab.DOWNLOADS -> DownloadsScreen(searchVm) { showSettings = true }
                }
            }
        }
        SnackbarHost(
            hostState = playbackNotice,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 160.dp)
        )
        AnimatedContent(
            targetState = openPlaylist,
            transitionSpec = {
                (fadeIn(tween(300)) + scaleIn(tween(300), initialScale = 1.035f) + slideInVertically(tween(300)) { it / 18 }) togetherWith
                    (fadeOut(tween(240)) + scaleOut(tween(240), targetScale = 1.035f) + slideOutVertically(tween(240)) { it / 18 })
            },
            label = "detalle de playlist"
        ) { playlist ->
            playlist?.let { PlaylistScreen(it, state, vm, accent, { fullPlayer = true }) { openPlaylist = null } }
        }
        AnimatedContent(
            targetState = fullPlayer,
            transitionSpec = { Motion.riseIn togetherWith Motion.sinkOut },
            label = "reproductor completo"
        ) { visible ->
            if (visible) state.currentSong?.let { song ->
                FullPlayer(song, state, vm, accent,
                    Modifier.sharedElement(rememberSharedContentState("artwork-${song.id}"), this@AnimatedContent, boundsTransform = { _, _ -> tween(450) })) { fullPlayer = false }
            }
        }
        // First time: the listener picks their favorite artists, the start of their own Home.
        androidx.compose.animation.AnimatedVisibility(pickArtists, enter = fadeIn(tween(400)) + slideInVertically(tween(450)) { it / 8 },
            exit = fadeOut(tween(300)) + slideOutVertically(tween(300)) { it / 8 }) {
            ArtistPickerScreen(firstTime = true) { changed -> pickArtists = false; if (changed) onlineVm.refresh() }
        }
        androidx.compose.animation.AnimatedVisibility(showSettings, enter = Motion.enterFromEnd, exit = Motion.exitToEnd) {
            SettingsScreen(vm, tasteChanged = onlineVm::refresh) { showSettings = false }
        }
    }
    }
}

/**
 * Floating glass navigation that adapts to the user (see AdaptiveChrome.kt): with labels while they
 * interact, a slimmer icon-only capsule after a few quiet seconds, and a small handle after longer.
 * Width, height, opacity and blur change together with springs, so it never jumps; a touch brings
 * it back at once (and tapping the handle shows it too).
 */
@Composable
private fun BottomBar(selected: Tab, accent: Color, activeDownloads: Int, level: ChromeLevel, change: (Tab) -> Unit) {
    val springy = spring<Float>(dampingRatio = .82f, stiffness = 320f)
    val width by animateFloatAsState(when (level) { ChromeLevel.FULL -> 1f; ChromeLevel.COMPACT -> .76f; ChromeLevel.HANDLE -> .26f }, springy, label = "ancho de barra")
    // At the last level the bar folds away completely (no handle) and the mini player sinks into
    // its place; any touch brings it back.
    val height by animateDpAsState(when (level) { ChromeLevel.FULL -> 70.dp; ChromeLevel.COMPACT -> 52.dp; ChromeLevel.HANDLE -> 0.dp },
        spring(dampingRatio = .82f, stiffness = 320f), label = "alto de barra")
    val icons by animateFloatAsState(if (level == ChromeLevel.HANDLE) 0f else 1f, tween(260), label = "iconos de barra")
    val labels by animateFloatAsState(if (level == ChromeLevel.FULL) 1f else 0f, tween(220), label = "textos de barra")
    val glass by animateFloatAsState(when (level) { ChromeLevel.FULL -> .86f; ChromeLevel.COMPACT -> .80f; ChromeLevel.HANDLE -> .62f }, tween(300), label = "vidrio de barra")
    val gap by animateDpAsState(if (level == ChromeLevel.HANDLE) 0.dp else 6.dp, spring(dampingRatio = .82f, stiffness = 320f), label = "margen de barra")
    if (height < 1.dp && level == ChromeLevel.HANDLE) return
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = gap), contentAlignment = Alignment.Center) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = glass),
            shape = RoundedCornerShape(30.dp),
            border = RMusicStyle.glassBorder,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(width).height(height)
                .semantics { if (level == ChromeLevel.HANDLE) contentDescription = "Mostrar navegación" }
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (icons > 0f) Row(
                    Modifier.fillMaxSize().padding(horizontal = 6.dp)
                        .graphicsLayer { alpha = icons; scaleX = .9f + .1f * icons; scaleY = .9f + .1f * icons }
                        .blur(((1f - icons) * 8f).dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Tab.entries.forEach { tab ->
                        val active = tab == selected
                        val pillAlpha by animateFloatAsState(if (active) 1f else 0f, tween(260), label = "fondo de pestaña")
                        val pillWidth by animateFloatAsState(if (active) 1f else .55f, spring(dampingRatio = .6f, stiffness = 500f), label = "ancho de indicador")
                        val tint by animateColorAsState(if (active) Color.White else Color.White.copy(.62f), tween(220), label = "color de pestaña")
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            Modifier.weight(1f).fillMaxHeight().clickable(interactionSource = interaction, indication = null, onClickLabel = tab.label) { change(tab) },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
                        ) {
                            Box(Modifier.width(54.dp).height(30.dp), contentAlignment = Alignment.Center) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(pillWidth).graphicsLayer { alpha = pillAlpha }
                                    .clip(RoundedCornerShape(16.dp)).background(accent.copy(alpha = .45f)))
                                BadgedBox(badge = {
                                    if (tab == Tab.DOWNLOADS && activeDownloads > 0) Badge(containerColor = accent, contentColor = Color.Black) {
                                        Text(if (activeDownloads > 99) "99+" else activeDownloads.toString())
                                    }
                                }) {
                                    Icon(if (active) tab.activeIcon else tab.icon, tab.label, Modifier.size(24.dp), tint = tint)
                                }
                            }
                            if (labels > 0.01f) Text(tab.label, fontSize = 11.sp, maxLines = 1, color = tint,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                // The label keeps its real height (large system fonts included) and folds
                                // away with the animation instead of being cut at a fixed size.
                                modifier = Modifier.padding(top = (3f * labels).dp).layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, (placeable.height * labels).roundToInt()) { placeable.placeRelative(0, 0) }
                                }.graphicsLayer { alpha = labels; translationY = (1f - labels) * 8f })
                        }
                    }
                }
            }
        }
    }
}


internal fun sortedSongs(state: LibraryState, query: String): List<Song> {
    val filtered = state.songs.filter { query.isBlank() || it.title.contains(query, true) || it.artist.contains(query, true) || it.album.contains(query, true) }
    val sorted = when (state.sort) {
        SortMode.MANUAL -> {
            val positions = state.manualSongOrder.withIndex().associate { it.value to it.index }
            filtered.sortedWith(compareBy<Song> { positions[it.id] ?: Int.MAX_VALUE }.thenBy { it.title.lowercase() })
        }
        SortMode.TITLE -> filtered.sortedBy { it.title.lowercase() }; SortMode.ARTIST -> filtered.sortedBy { it.artist.lowercase() }
        SortMode.ALBUM -> filtered.sortedBy { it.album.lowercase() }; SortMode.GENRE -> filtered.sortedBy { it.genre.lowercase() }
        SortMode.ADDED -> filtered.sortedBy { it.dateAdded }; SortMode.MOST_PLAYED -> filtered.sortedBy { state.playCounts[it.id] ?: 0 }
        SortMode.RECENT -> filtered.sortedBy { state.recent[it.id] ?: 0 }
    }
    return if (state.ascending || state.sort == SortMode.MANUAL) sorted else sorted.reversed()
}

@Composable
internal fun SongRow(song: Song, state: LibraryState, vm: LibraryViewModel, queue: List<Song>, selected: Boolean? = null, select: (() -> Unit)? = null, delete: (() -> Unit)? = null,
    manualOrder: Boolean = false, moveUp: (() -> Unit)? = null, moveDown: (() -> Unit)? = null) {
    val gesture = Modifier.pointerInput(song.id, delete, selected, select) {
        detectTapGestures(onPress = {
            val released = withTimeoutOrNull(1000L) { tryAwaitRelease() }
            when {
                released == true -> if (selected != null) select?.invoke() else vm.play(song, queue)
                released == null && delete != null -> { delete(); tryAwaitRelease() }
            }
        })
    }
    Surface(color = MaterialTheme.colorScheme.surface, shape = RMusicStyle.card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.height(RMusicStyle.rowHeight), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().then(gesture).padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(song, Modifier.requiredSize(RMusicStyle.coverSize), RMusicStyle.artwork)
                Column(Modifier.weight(1f).padding(horizontal = 11.dp)) { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp); Text("${song.artist} - ${song.album}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.62f), fontSize = 13.sp) }
            }
            if (selected != null) Checkbox(selected, { select?.invoke() })
            else {
                IconButton({ vm.toggleFavorite(song.id) }) { Icon(if (song.id in state.favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favorito") }
                if (manualOrder) Column {
                    IconButton(onClick = { moveUp?.invoke() }, enabled = moveUp != null, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.KeyboardArrowUp, "Subir ${song.title}") }
                    IconButton(onClick = { moveDown?.invoke() }, enabled = moveDown != null, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.KeyboardArrowDown, "Bajar ${song.title}") }
                }
            }
        }
    }
}

/**
 * The mini player. Full: cover, song and artist, play/pause and next, with the progress line.
 * Compact (after a few quiet seconds, see AdaptiveChrome.kt): a narrower capsule with a small
 * cover, the song and play/pause only, so playback always stays in reach. A tap on the compact
 * player opens it back up; a tap on the full one opens the player screen.
 */
@Composable
private fun MiniPlayer(song: Song, state: LibraryState, vm: LibraryViewModel, accent: Color, level: ChromeLevel, open: () -> Unit,
                       toggle: () -> Unit, previous: () -> Unit, next: () -> Unit, artworkModifier: Modifier = Modifier) {
    val progress by vm.playbackProgress.collectAsStateWithLifecycle()
    val compact = level != ChromeLevel.FULL
    val compactNow by rememberUpdatedState(compact)
    // Whether the finger came down on the compact player: then the tap only opens it back up.
    val pressedCompact = remember { booleanArrayOf(false) }
    val springy = spring<Dp>(dampingRatio = .82f, stiffness = 320f)
    val side by animateDpAsState(if (compact) 44.dp else 18.dp, springy, label = "ancho del mini reproductor")
    val height by animateDpAsState(if (compact) 54.dp else 70.dp, springy, label = "alto del mini reproductor")
    val cover by animateDpAsState(if (compact) 40.dp else 54.dp, springy, label = "portada del mini reproductor")
    val extra by animateFloatAsState(if (compact) 0f else 1f, tween(260), label = "detalles del mini reproductor")
    var horizontalDrag = 0f
    val swipeModifier = Modifier.pointerInput(song.id) {
        detectHorizontalDragGestures(
            onDragStart = { horizontalDrag = 0f },
            onHorizontalDrag = { _, amount -> horizontalDrag += amount },
            onDragEnd = {
                when {
                    horizontalDrag <= -size.width * .12f -> next()
                    horizontalDrag >= size.width * .12f -> previous()
                }
                horizontalDrag = 0f
            },
            onDragCancel = { horizontalDrag = 0f }
        )
    }
    val pressWatch = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (event.changes.any { it.pressed && !it.previousPressed }) pressedCompact[0] = compactNow
            }
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = .82f),
        shape = RoundedCornerShape(34.dp),
        border = RMusicStyle.glassBorder,
        tonalElevation = 0.dp,
        modifier = Modifier.padding(horizontal = side, vertical = 2.dp).fillMaxWidth().then(pressWatch).then(swipeModifier)
            .clickable(onClickLabel = if (compact) "Mostrar controles" else "Abrir reproductor") { if (!pressedCompact[0]) open() }
    ) {
        Column {
            Row(Modifier.height(height).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(song, artworkModifier.size(cover), 22.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp).clipToBounds()) {
                    AnimatedContent(targetState = song, transitionSpec = { (slideInVertically(tween(280)) { it / 3 } + fadeIn(tween(280))) togetherWith (slideOutVertically(tween(200)) { -it / 3 } + fadeOut(tween(200))) }, label = "texto mini") { s ->
                        Column {
                            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                            // The artist folds away in the compact player; an unknown one is not shown at all.
                            val artist = s.artist.takeIf { it.isNotBlank() && it != "Artista desconocido" && it != "<unknown>" }
                            if (artist != null && extra > 0.01f) Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.62f),
                                modifier = Modifier.layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, (placeable.height * extra).roundToInt()) { placeable.placeRelative(0, 0) }
                                }.graphicsLayer { alpha = extra })
                        }
                    }
                }
                IconButton(toggle, Modifier.size(44.dp)) {
                    AnimatedContent(targetState = state.isPlaying, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) }, label = "icono mini") { playing ->
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pausar" else "Reproducir", Modifier.size(26.dp))
                    }
                }
                if (extra > 0.01f) IconButton(next, Modifier.size((44f * extra).dp).graphicsLayer { alpha = extra; scaleX = extra; scaleY = extra }) {
                    Icon(Icons.Default.SkipNext, "Siguiente", Modifier.size(26.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(if (compact) 2.dp else 3.dp).background(Color.White.copy(.18f))) {
                Box(Modifier.fillMaxWidth(if (progress.duration > 0) (progress.position.toFloat() / progress.duration).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(accent))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullPlayer(song: Song, state: LibraryState, vm: LibraryViewModel, accent: Color, artworkModifier: Modifier = Modifier, close: () -> Unit) {
    val context = LocalContext.current
    val progress by vm.playbackProgress.collectAsStateWithLifecycle()
    var lyricsExpanded by remember(song.id) { mutableStateOf(false) }
    // Where the finger is while dragging the progress bar; the seek happens on release.
    var dragPosition by remember(song.id) { mutableStateOf<Float?>(null) }
    // Official music video of the song, when YouTube has one; shown in place of the cover.
    var videoIds by remember(song.id) { mutableStateOf<List<String>>(emptyList()) }
    var videoOn by remember(song.id) { mutableStateOf(false) }
    var videoReady by remember(song.id) { mutableStateOf(false) }
    var videoFullscreen by remember(song.id) { mutableStateOf(false) }
    val network by com.rmusic.player.engine.NetworkMonitor.restored.collectAsStateWithLifecycle()
    LaunchedEffect(song.id, network) { if (videoIds.isEmpty()) videoIds = MusicVideoFinder.find(song.title, song.artist, song.duration) }
    // Canvas: in Audio mode the clip fills the screen behind the controls, and once it really plays
    // it takes the place of the big cover (a small one stays next to the title).
    val settings = LocalRMusicSettings.current
    val canvasOn = settings.videoBackground && videoIds.isNotEmpty() && !videoOn && !videoFullscreen
    var canvasPlaying by remember(song.id) { mutableStateOf(false) }
    LaunchedEffect(canvasOn) { if (!canvasOn) canvasPlaying = false }
    val canvasShown = canvasOn && canvasPlaying
    // Cover and video cross-fade slowly (2.5 s), and the layout settles in the same time.
    val canvasTween = 2_500
    val coverAlpha by animateFloatAsState(if (canvasShown) 0f else 1f, tween(canvasTween, easing = FastOutSlowInEasing), label = "portada bajo el video")
    // Cover breathes when playback pauses; control tints fade instead of snapping.
    val artScale by animateFloatAsState(if (state.isPlaying) 1f else .92f, spring(dampingRatio = .7f, stiffness = 260f), label = "escala de portada")
    val shuffleAlpha by animateFloatAsState(if (state.shuffleEnabled) 1f else .45f, tween(220), label = "aleatorio")
    val repeatAlpha by animateFloatAsState(if (state.repeatMode == Player.REPEAT_MODE_OFF) .45f else 1f, tween(220), label = "repetir")


    val currentLine = state.lyrics.lines.indexOfLast { it.timeMs <= progress.position }.coerceAtLeast(0)
    val lyricsListState = rememberLazyListState()
    val lyricParagraphs = remember(state.lyrics.lines, state.lyrics.plain) {
        if (state.lyrics.lines.isNotEmpty()) {
            val groupSize = kotlin.math.ceil(state.lyrics.lines.size / 2.0).toInt().coerceAtLeast(1)
            state.lyrics.lines.chunked(groupSize).take(2).map { it.map { line -> line.text } }
        } else state.lyrics.plain.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotBlank() }.take(2).map { listOf(it) }
    }
    val foreground = Color.White
    var horizontalDrag = 0f
    val swipeModifier = Modifier.pointerInput(song.id, lyricsExpanded) {
        if (!lyricsExpanded) detectHorizontalDragGestures(
            onDragStart = { horizontalDrag = 0f },
            onHorizontalDrag = { _, amount -> horizontalDrag += amount },
            onDragEnd = {
                when {
                    horizontalDrag <= -size.width * .12f -> vm.next()
                    horizontalDrag >= size.width * .12f -> vm.previous()
                }
                horizontalDrag = 0f
            },
            onDragCancel = { horizontalDrag = 0f }
        )
    }
    LaunchedEffect(song.id, lyricsExpanded, currentLine, state.lyrics.lines) {
        if (lyricsExpanded && state.lyrics.lines.isNotEmpty()) {
            val safeLine = currentLine.coerceIn(0, state.lyrics.lines.lastIndex)
            val inset = (lyricsListState.layoutInfo.viewportEndOffset / 3).coerceAtLeast(0)
            lyricsListState.animateScrollToItem(safeLine, scrollOffset = -inset)
        }
    }
    // This overlay owns Back before the album, playlist or search beneath it.
    BackHandler {
        when {
            videoFullscreen -> videoFullscreen = false
            lyricsExpanded -> lyricsExpanded = false
            else -> close()
        }
    }
    Surface(Modifier.fillMaxSize().then(swipeModifier), color = Color.Transparent, contentColor = foreground) { RMusicBackground(forceArtworkBlur = true) {
        // Full player uses the current song cover as its own ambient layer so this remains
        // correct even when the global dynamic-color artwork is still loading.
        AsyncImage(
            model = rememberArtworkRequest(song.artworkUri, 768),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().scale(1.10f).blur(34.dp),
            contentScale = ContentScale.Crop,
            alpha = .56f * coverAlpha
        )
        // The song's music video, vertical and blurred, behind the cover (Audio mode only: in Video
        // mode the clip itself is on screen). A transparent layer on top keeps every touch for the
        // player, so swiping between songs still works over the video.
        if (canvasOn) {
            Box(Modifier.fillMaxSize()) {
                MusicVideoPlayer(videoIds, progress.position, state.isPlaying, Modifier.fillMaxSize(), background = true, audioPosition = vm::livePosition,
                    onPlaying = { canvasPlaying = true },
                    onUnavailable = { videoIds = emptyList(); videoOn = false })
                Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
            }
        }
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            MaterialTheme.colorScheme.primaryContainer.copy(.18f),
                            MaterialTheme.colorScheme.background.copy(.58f),
                            MaterialTheme.colorScheme.background.copy(.88f)
                        )
                    )
                )
                .background(Color.Black.copy(alpha = .10f))
        )
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 30.dp)) {
            val compact = maxHeight < 650.dp
            val coverSize = minOf(maxWidth, 360.dp, (maxHeight - 405.dp).coerceAtLeast(72.dp))
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (lyricsExpanded) lyricsExpanded = false else close() }, Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(.28f))) {
                    Icon(if (lyricsExpanded) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.KeyboardArrowDown, "Cerrar", Modifier.size(26.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    // Like the song/video switch of music apps: only when the song has a real clip.
                    androidx.compose.animation.AnimatedVisibility(videoIds.isNotEmpty() && !lyricsExpanded,
                        enter = fadeIn(tween(300)) + scaleIn(tween(300, easing = Motion.Emphasized), initialScale = .8f),
                        exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = .8f)) {
                        AudioVideoSwitch(videoOn, accent) { video -> videoOn = video; if (!video) videoReady = false }
                    }
                }
                if (lyricsExpanded) {
                    IconButton(
                        onClick = { vm.synchronizeLyrics(song) },
                        modifier = Modifier.size(48.dp),
                        enabled = !state.lyricsSynchronizing
                    ) {
                        if (state.lyricsSynchronizing) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = foreground)
                        } else {
                            Icon(Icons.Default.Sync, "Sincronizar letra", Modifier.size(24.dp))
                        }
                    }
                } else {
                    TvCastButton(vm)
                    SleepTimerButton(state.sleepTimerEndsAt, progress.position, vm::setSleepTimer)
                    PlayerDownloadButton(song, state.songs)
                }
            }
            if (lyricsExpanded) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Letra", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        if (state.lyrics.source.isNotBlank() && (state.lyrics.plain.isNotBlank() || state.lyrics.lines.isNotEmpty())) {
                            Text("Letras proporcionadas por ${state.lyrics.source}", fontSize = 12.sp,
                                color = foreground.copy(.65f), modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    if (state.lyrics.lines.isNotEmpty()) {
                        Text("AHORA", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = foreground.copy(.58f))
                    }
                }
                LazyColumn(
                    state = lyricsListState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 54.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    if (state.lyrics.lines.isNotEmpty()) items(state.lyrics.lines.size) { index ->
                        val line = state.lyrics.lines[index]
                        val current = index == currentLine
                        val distance = kotlin.math.abs(index - currentLine)
                        val emphasis by animateFloatAsState(
                            targetValue = when {
                                current -> 1f
                                distance == 1 -> .62f
                                else -> .30f
                            },
                            animationSpec = tween(260),
                            label = "énfasis de verso"
                        )
                        val scale by animateFloatAsState(
                            targetValue = if (current) 1f else .94f,
                            animationSpec = spring(dampingRatio = .82f, stiffness = 500f),
                            label = "escala de verso"
                        )
                        Text(
                            line.text,
                            fontSize = if (current) 27.sp else 22.sp,
                            lineHeight = if (current) 36.sp else 30.sp,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                            color = foreground.copy(alpha = emphasis),
                            modifier = Modifier.fillMaxWidth()
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .clickable { vm.seek(line.timeMs) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            textAlign = TextAlign.Center
                        )
                    } else if (lyricParagraphs.isNotEmpty()) items(lyricParagraphs) { paragraph ->
                        Text(paragraph.first(), Modifier.fillMaxWidth().padding(horizontal = 12.dp), fontSize = 22.sp, lineHeight = 34.sp, textAlign = TextAlign.Center)
                    } else item {
                        Text(state.lyrics.message, Modifier.fillMaxWidth().padding(vertical = 48.dp), fontSize = 21.sp, lineHeight = 32.sp, textAlign = TextAlign.Center, color = foreground.copy(.68f))
                    }
                }
                return@Column
            }
            Spacer(Modifier.weight(1f))
            val showVideo = videoOn && videoIds.isNotEmpty() && !videoFullscreen
            AnimatedContent(showVideo, transitionSpec = { Motion.morph() }, contentAlignment = Alignment.Center, label = "portada o video") { video ->
                if (video) {
                    // Edge to edge, across the side margins of the player.
                    Box(Modifier.requiredWidth(this@BoxWithConstraints.maxWidth + 60.dp).aspectRatio(16f / 9f).background(Color.Black)) {
                        MusicVideoPlayer(videoIds, progress.position, state.isPlaying, Modifier.fillMaxSize(), audioPosition = vm::livePosition,
                            onReady = { videoReady = true },
                            onUnavailable = { videoIds = emptyList(); videoOn = false; videoReady = false },
                            onDoubleTap = { videoFullscreen = true })
                        androidx.compose.animation.AnimatedVisibility(!videoReady, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                            CircularProgressIndicator(Modifier.size(32.dp), color = Color.White, strokeWidth = 2.dp)
                        }
                    }
                } else {
                    Artwork(song, artworkModifier.size(coverSize).graphicsLayer { scaleX = artScale; scaleY = artScale; alpha = coverAlpha }, 22.dp, sizePx = 768)
                }
            }
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { androidx.compose.animation.AnimatedVisibility(canvasShown, enter = fadeIn(tween(canvasTween)) + androidx.compose.animation.expandHorizontally(tween(canvasTween, easing = FastOutSlowInEasing)), exit = fadeOut(tween(200)) + androidx.compose.animation.shrinkHorizontally()) { Artwork(song, Modifier.padding(end = 10.dp).size(42.dp), 8.dp) }; Column(Modifier.weight(1f)) { Text(song.title, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(song.artist, fontSize = 20.sp, color = foreground.copy(.72f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(song.album, color = foreground.copy(.55f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                // Video or cover, right here: the same preference as Ajustes > Videoclip de fondo.
                if (videoIds.isNotEmpty() && !videoOn) IconButton({ settingsPreferences(context).edit().putBoolean("video_background", !settings.videoBackground).apply() }, Modifier.size(48.dp)) {
                    Icon(if (settings.videoBackground) Icons.Default.Image else Icons.Default.Movie,
                        if (settings.videoBackground) "Mostrar la portada" else "Mostrar el videoclip", Modifier.size(24.dp))
                }
                IconButton({ vm.toggleFavorite(song.id) }, Modifier.size(48.dp)) { Icon(if (song.id in state.favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (song.id in state.favorites) "Quitar de favoritos" else "Agregar a favoritos", Modifier.size(26.dp), tint = if (song.id in state.favorites) Color(0xFFFF4D6D) else Color.White) } }
            // With the music video on screen the lyrics step aside and their space closes: the title
            // goes down next to the controls and the clip keeps the upper part of the screen.
            val lyricsHeight by androidx.compose.animation.core.animateDpAsState(
                if (canvasShown) 2.dp else if (compact) 76.dp else 94.dp, tween(canvasTween, easing = FastOutSlowInEasing), label = "espacio de la letra")
            Box(Modifier.fillMaxWidth().height(lyricsHeight), contentAlignment = Alignment.Center) {
            if (canvasShown) Unit
            else if (state.lyrics.lines.isNotEmpty()) {
                state.lyrics.lines.getOrNull(currentLine)?.let { line ->
                    KaraokeLyric(
                        line = line,
                        nextTimeMs = state.lyrics.lines.getOrNull(currentLine + 1)?.timeMs ?: progress.duration,
                        positionMs = progress.position,
                        color = foreground,
                        compact = compact,
                        modifier = Modifier.fillMaxWidth()
                            .clickable(onClickLabel = "Abrir letra") { lyricsExpanded = true }
                            .padding(horizontal = 12.dp)
                    )
                }
            } else if (state.lyrics.plain.isNotBlank()) {
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(onClickLabel = "Abrir letra completa") { lyricsExpanded = true }, horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        state.lyrics.plain.trim(),
                        fontSize = if (compact) 16.sp else 18.sp,
                        lineHeight = if (compact) 20.sp else 24.sp,
                        color = foreground.copy(.88f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        "Letra sin sincronizar · Toca para ver completa",
                        fontSize = 12.sp,
                        color = foreground.copy(.55f),
                        modifier = Modifier.padding(top = 4.dp),
                        textAlign = TextAlign.Center
                    )
                }
            } else if (state.lyrics.message.isNotBlank()) {
                Text(
                    state.lyrics.message,
                    fontSize = 14.sp,
                    color = foreground.copy(.62f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            }
            // With the music video the free space goes above the title (to the clip), not here, so the
            // song's name sits right on top of the progress bar.
            val lowerSpace by animateFloatAsState(if (canvasShown) .02f else 1f, tween(canvasTween, easing = FastOutSlowInEasing), label = "espacio inferior")
            Spacer(Modifier.weight(lowerSpace))
            // A thin progress line (3 dp) with a small round thumb; the touch area stays full height.
            val sliderColors = SliderDefaults.colors(
                thumbColor = foreground,
                activeTrackColor = foreground,
                inactiveTrackColor = foreground.copy(alpha = .30f)
            )
            Slider(
                value = (dragPosition ?: progress.position.toFloat()).coerceAtLeast(0f),
                onValueChange = { dragPosition = it },
                onValueChangeFinished = { dragPosition?.let { vm.seek(it.toLong()) }; dragPosition = null },
                valueRange = 0f..progress.duration.toFloat().coerceAtLeast(1f),
                colors = sliderColors,
                thumb = { Box(Modifier.size(if (dragPosition != null) 16.dp else 12.dp).background(foreground, CircleShape)) },
                track = { sliderState ->
                    SliderDefaults.Track(sliderState = sliderState, modifier = Modifier.height(3.dp), colors = sliderColors,
                        thumbTrackGapSize = 0.dp, drawStopIndicator = null)
                }
            ); val shownPosition = dragPosition?.toLong() ?: progress.position; Row(Modifier.fillMaxWidth()) { Text(formatTime(shownPosition), fontSize = 12.sp); Spacer(Modifier.weight(1f)); Text("-${formatTime((progress.duration - shownPosition).coerceAtLeast(0))}", fontSize = 12.sp) }
            Row(Modifier.fillMaxWidth().padding(top = if (canvasShown) 2.dp else 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(vm::toggleShuffle, Modifier.size(40.dp)) {
                    Icon(Icons.Default.Shuffle, if (state.shuffleEnabled) "Desactivar aleatorio" else "Activar aleatorio", Modifier.size(22.dp), tint = foreground.copy(alpha = shuffleAlpha))
                }
                IconButton(vm::previous, Modifier.size(48.dp)) { Icon(Icons.Default.SkipPrevious, "Anterior", Modifier.size(32.dp)) }
                Surface(onClick = vm::togglePlayback, color = foreground.copy(.94f), contentColor = Color.Black, shape = CircleShape, modifier = Modifier.size(72.dp).pressScale()) { Box(contentAlignment = Alignment.Center) { AnimatedContent(targetState = state.isPlaying, transitionSpec = { (fadeIn(tween(160)) + scaleIn(tween(240), initialScale = .6f)) togetherWith (fadeOut(tween(120)) + scaleOut(tween(160), targetScale = .6f)) }, label = "icono reproducir") { playing -> Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pausar" else "Reproducir", Modifier.size(38.dp)) } } }
                IconButton(vm::next, Modifier.size(48.dp)) { Icon(Icons.Default.SkipNext, "Siguiente", Modifier.size(32.dp)) }
                IconButton(vm::cycleRepeatMode, Modifier.size(40.dp)) {
                    Icon(
                        if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        when (state.repeatMode) { Player.REPEAT_MODE_ALL -> "Repetir toda la cola"; Player.REPEAT_MODE_ONE -> "Repetir esta canción"; else -> "Activar repetición" },
                        modifier = Modifier.size(22.dp),
                        tint = foreground.copy(alpha = repeatAlpha)
                    )
                }
            }
        }
        }
        if (videoFullscreen && videoIds.isNotEmpty()) MusicVideoFullscreen(videoIds, progress.position, state.isPlaying, vm::livePosition,
            close = { videoFullscreen = false },
            onUnavailable = { videoIds = emptyList(); videoOn = false; videoFullscreen = false })
    } }
}

/** The music video over the whole screen, turned to landscape; Back or the button returns. */
@Composable
private fun MusicVideoFullscreen(ids: List<String>, positionMs: Long, playing: Boolean, audioPosition: () -> Long, close: () -> Unit, onUnavailable: () -> Unit) {
    val activity = LocalContext.current as? android.app.Activity
    DisposableEffect(activity) {
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        // Immersive: the status and navigation bars hide (a swipe from the edge shows them briefly).
        val insets = activity?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        insets?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose {
            insets?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            if (previous != null) activity.requestedOrientation = previous
        }
    }
    var ready by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        MusicVideoPlayer(ids, positionMs, playing, Modifier.fillMaxSize(), onReady = { ready = true }, onUnavailable = onUnavailable, onDoubleTap = close, audioPosition = audioPosition)
        if (!ready) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        IconButton(close, Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp)) {
            Icon(Icons.Default.FullscreenExit, "Salir de pantalla completa", tint = Color.White)
        }
    }
}

/**
 * "Audio | Vídeo" pill of the player: the coloured thumb slides to the chosen side. It takes the
 * width the header leaves (at most 156 dp) and shows icons instead of words when that is narrow,
 * so large system fonts never cut the labels or push the thumb out of the pill.
 */
@Composable
private fun AudioVideoSwitch(video: Boolean, accent: Color, change: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.height(38.dp).widthIn(max = 156.dp).fillMaxWidth()) {
        val segment = maxWidth / 2
        val words = segment >= 70.dp
        val offset by androidx.compose.animation.core.animateDpAsState(if (video) segment else 0.dp,
            spring(dampingRatio = .75f, stiffness = 520f), label = "selector audio video")
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Color.Black.copy(.42f))) {
            Box(Modifier.offset(x = offset).width(segment).fillMaxHeight().padding(3.dp).clip(CircleShape).background(accent))
            Row(Modifier.fillMaxSize()) {
                listOf(false to "Audio", true to "Vídeo").forEach { (isVideo, label) ->
                    val selected = isVideo == video
                    val color by animateColorAsState(if (selected) Color.Black else Color.White, tween(220), label = "texto selector")
                    Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).clickable(onClickLabel = label) { change(isVideo) },
                        contentAlignment = Alignment.Center) {
                        if (words) Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        else Icon(if (isVideo) Icons.Default.Videocam else Icons.Default.MusicNote, label, Modifier.size(20.dp), tint = color)
                    }
                }
            }
        }
    }
}

/** Stops playback after a chosen time; the label counts down while it is active. */
@Composable
private fun SleepTimerButton(endsAt: Long?, tick: Long, set: (Int?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val remainingMinutes = remember(endsAt, tick) {
        endsAt?.let { ((it - android.os.SystemClock.elapsedRealtime()) / 60_000L + 1).coerceAtLeast(1) }
    }
    Box {
        if (remainingMinutes != null) {
            TextButton({ menu = true }, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                Icon(Icons.Default.Bedtime, null, Modifier.size(20.dp))
                Text("$remainingMinutes min", Modifier.padding(start = 6.dp), fontSize = 13.sp)
            }
        } else IconButton({ menu = true }, Modifier.size(48.dp)) { Icon(Icons.Default.Bedtime, "Temporizador de apagado", Modifier.size(22.dp)) }
        DropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.80f), shape = RoundedCornerShape(22.dp), tonalElevation = 0.dp) {
            Text("Detener reproducción en", fontSize = 12.sp, color = Color.White.copy(.62f), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            listOf(15, 30, 45, 60, 90).forEach { minutes ->
                DropdownMenuItem(text = { Text("$minutes minutos") }, onClick = { set(minutes); menu = false })
            }
            if (endsAt != null) DropdownMenuItem(text = { Text("Desactivar temporizador") }, leadingIcon = { Icon(Icons.Default.Close, null) }, onClick = { set(null); menu = false })
        }
    }
}

@Composable
private fun KaraokeLyric(line: LyricLine, nextTimeMs: Long, positionMs: Long, color: Color, compact: Boolean, modifier: Modifier = Modifier) {
    val faded = color.copy(alpha = .42f)
    val text = buildAnnotatedString {
        if (line.words.isNotEmpty()) {
            line.words.forEach { word ->
                val fraction = ((positionMs - word.startMs).toFloat() / (word.endMs - word.startMs).coerceAtLeast(1L))
                    .coerceIn(0f, 1f)
                val painted = (word.text.length * fraction).toInt().coerceIn(0, word.text.length)
                pushStyle(SpanStyle(color = color)); append(word.text.take(painted)); pop()
                pushStyle(SpanStyle(color = faded)); append(word.text.drop(painted)); pop()
            }
        } else {
            val fraction = ((positionMs - line.timeMs).toFloat() / (nextTimeMs - line.timeMs).coerceAtLeast(1L))
                .coerceIn(0f, 1f)
            val painted = (line.text.length * fraction).toInt().coerceIn(0, line.text.length)
            pushStyle(SpanStyle(color = color)); append(line.text.take(painted)); pop()
            pushStyle(SpanStyle(color = faded)); append(line.text.drop(painted)); pop()
        }
    }
    Text(
        text,
        fontSize = if (compact) 18.sp else 22.sp,
        lineHeight = if (compact) 24.sp else 30.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun PlaylistScreen(original: Playlist, state: LibraryState, vm: LibraryViewModel, accent: Color, openPlayer: () -> Unit, close: () -> Unit) {
    val playlist = state.playlists.firstOrNull { it.id == original.id } ?: return
    val playlistSongs = playlist.songIds.mapNotNull { id -> state.songs.firstOrNull { it.id == id } }
    var playlistSort by remember(playlist.id) { mutableStateOf(PlaylistSort.MANUAL) }
    val songs = remember(playlistSongs, state.recent, playlistSort) {
        when (playlistSort) {
            PlaylistSort.MANUAL -> playlistSongs
            PlaylistSort.TITLE -> playlistSongs.sortedBy { it.title.lowercase() }
            PlaylistSort.ALBUM -> playlistSongs.sortedWith(compareBy<Song> { it.album.lowercase() }.thenBy { it.title.lowercase() })
            PlaylistSort.RECENT -> playlistSongs.sortedByDescending { state.recent[it.id] ?: 0 }
        }
    }
    var adding by remember { mutableStateOf(false) }; var remove by remember { mutableStateOf<Song?>(null) }
    var editing by remember(playlist.id) { mutableStateOf(false) }
    val selectedSongIds = remember(playlist.id) { mutableStateMapOf<Long, Boolean>() }
    var sortMenu by remember { mutableStateOf(false) }
    var optionsMenu by remember { mutableStateOf(false) }
    var deletePlaylist by remember { mutableStateOf(false) }
    var renamePlaylist by remember { mutableStateOf(false) }
    val foreground = Color.White
    BackHandler {
        when {
            adding -> adding = false
            editing -> { editing = false; selectedSongIds.clear() }
            else -> close()
        }
    }
    CompositionLocalProvider(LocalContentColor provides foreground) { RMusicBackground(Modifier.statusBarsPadding().navigationBarsPadding()) {
        if (adding) {
            val available = state.songs.filter { it.id !in playlist.songIds }
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.height(64.dp).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ adding = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar") }
                    Text("Agregar canciones", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) { items(available, key = { it.id }) { song -> PlaylistSongRow(song, foreground, { vm.addToPlaylist(playlist.id, song.id) }, null) }; if (available.isEmpty()) item { Text("Ya agregaste todas las canciones.", modifier = Modifier.padding(40.dp)) } }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(Modifier.height(64.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar") }
                        if (editing) {
                            Text("${selectedSongIds.size} seleccionadas", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            TextButton(
                                onClick = {
                                    vm.removeFromPlaylist(playlist.id, selectedSongIds.keys.toSet())
                                    selectedSongIds.clear(); editing = false
                                },
                                enabled = selectedSongIds.isNotEmpty()
                            ) { Text("Quitar") }
                            IconButton({ editing = false; selectedSongIds.clear() }) { Icon(Icons.Default.Close, "Cancelar selección") }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Box {
                                IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Ordenar") }
                                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.48f), shape = RoundedCornerShape(22.dp), tonalElevation = 0.dp) {
                                    PlaylistSort.entries.forEach { mode ->
                                        DropdownMenuItem(
                                            text = { Text(mode.label) },
                                            leadingIcon = { if (playlistSort == mode) Icon(Icons.Default.Check, null) },
                                            onClick = { playlistSort = mode; sortMenu = false }
                                        )
                                    }
                                }
                            }
                            Box {
                                IconButton({ optionsMenu = true }) { Icon(Icons.Default.MoreVert, "Opciones") }
                                DropdownMenu(expanded = optionsMenu, onDismissRequest = { optionsMenu = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.48f), shape = RoundedCornerShape(22.dp), tonalElevation = 0.dp) {
                                    DropdownMenuItem(text = { Text("Editar canciones") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { optionsMenu = false; editing = true })
                                    DropdownMenuItem(text = { Text("Renombrar playlist") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { optionsMenu = false; renamePlaylist = true })
                                    DropdownMenuItem(text = { Text("Eliminar playlist") }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) }, onClick = { optionsMenu = false; deletePlaylist = true })
                                }
                            }
                        }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PlaylistCover(songs, Modifier.size(220.dp))
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(playlist.name, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "RMusic  •  ${songs.size} canciones",
                        color = foreground.copy(.62f),
                        fontSize = 18.sp,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 22.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { adding = true },
                            border = BorderStroke(1.dp, foreground.copy(.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = foreground),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(7.dp))
                            Text("Agregar", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        Surface(
                            onClick = { songs.firstOrNull()?.let { vm.play(it, songs) } },
                            enabled = songs.isNotEmpty(),
                            color = foreground,
                            contentColor = if (foreground == Color.White) Color.Black else Color.White,
                            shape = CircleShape,
                            modifier = Modifier.size(62.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PlayArrow, "Reproducir playlist", Modifier.size(37.dp))
                            }
                        }
                    }
                }
                itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                    PlaylistSongRow(
                        song = song,
                        foreground = foreground,
                        click = {
                            if (editing) {
                                if (selectedSongIds.containsKey(song.id)) selectedSongIds.remove(song.id) else selectedSongIds[song.id] = true
                            } else {
                                vm.play(song, songs); openPlayer()
                            }
                        },
                        longClick = if (editing) null else ({ remove = song }),
                        selected = if (editing) song.id in selectedSongIds else null,
                        manualOrder = playlistSort == PlaylistSort.MANUAL && !editing,
                        moveUp = if (playlistSort == PlaylistSort.MANUAL && index > 0) ({ vm.movePlaylistSong(playlist.id, song.id, -1) }) else null,
                        moveDown = if (playlistSort == PlaylistSort.MANUAL && index < songs.lastIndex) ({ vm.movePlaylistSong(playlist.id, song.id, 1) }) else null
                    )
                }
                if (songs.isEmpty()) item {
                    Text(
                        "Esta playlist todavía no tiene canciones.",
                        color = foreground.copy(.62f),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }
    } }
    remove?.let { song -> AlertDialog(onDismissRequest = { remove = null }, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), tonalElevation = 0.dp, shape = RoundedCornerShape(28.dp), titleContentColor = Color.White, textContentColor = Color.White.copy(alpha = .76f), title = { Text("Quitar cancion") }, text = { Text("¿Quieres eliminar ${song.title} de esta playlist?") }, confirmButton = { TextButton({ vm.removeFromPlaylist(playlist.id, song.id); remove = null }) { Text("Quitar") } }, dismissButton = { TextButton({ remove = null }) { Text("Cancelar") } }) }
    if (renamePlaylist) PlaylistRenameDialog(playlist.name, { renamePlaylist = false }) { name ->
        vm.renamePlaylist(playlist.id, name)
        renamePlaylist = false
    }
    if (deletePlaylist) AlertDialog(
        onDismissRequest = { deletePlaylist = false },
        containerColor = MaterialTheme.colorScheme.surface.copy(.52f),
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(28.dp),
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = .76f),
        title = { Text("Eliminar playlist") },
        text = { Text("¿Quieres eliminar ${playlist.name}? Las canciones seguirán en tu biblioteca.") },
        confirmButton = {
            TextButton(onClick = { deletePlaylist = false; close(); vm.deletePlaylist(playlist.id) }) {
                Text("Eliminar")
            }
        },
        dismissButton = { TextButton(onClick = { deletePlaylist = false }) { Text("Cancelar") } }
    )
}

@Composable
private fun PlaylistSongRow(song: Song, foreground: Color, click: () -> Unit, longClick: (() -> Unit)?, selected: Boolean? = null,
    manualOrder: Boolean = false, moveUp: (() -> Unit)? = null, moveDown: (() -> Unit)? = null) {
    val gesture = Modifier.pointerInput(song.id, longClick) {
        detectTapGestures(onPress = {
            val released = withTimeoutOrNull(1000L) { tryAwaitRelease() }
            when {
                released == true -> click()
                released == null && longClick != null -> { longClick(); tryAwaitRelease() }
            }
        })
    }
    Surface(color = MaterialTheme.colorScheme.surface, contentColor = foreground, shape = RMusicStyle.card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.height(RMusicStyle.rowHeight).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().then(gesture), verticalAlignment = Alignment.CenterVertically) {
                Artwork(song, Modifier.requiredSize(RMusicStyle.coverSize), RMusicStyle.artwork)
                Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = foreground.copy(.62f))
                }
            }
            when {
                selected != null -> Checkbox(checked = selected, onCheckedChange = { click() })
                manualOrder -> Column {
                    IconButton(onClick = { moveUp?.invoke() }, enabled = moveUp != null, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.KeyboardArrowUp, "Subir ${song.title}") }
                    IconButton(onClick = { moveDown?.invoke() }, enabled = moveDown != null, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.KeyboardArrowDown, "Bajar ${song.title}") }
                }
                longClick != null -> Icon(Icons.Default.DragHandle, "Mantener presionado")
                else -> Icon(Icons.Default.Add, null)
            }
        }
    }
}

@Composable
private fun PlaylistRenameDialog(initialName: String, dismiss: () -> Unit, accept: (String) -> Unit) {
    var value by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = MaterialTheme.colorScheme.surface.copy(.70f),
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(28.dp),
        title = { Text("Renombrar playlist") },
        text = { OutlinedTextField(value, { value = it.take(80) }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton({ accept(value) }, enabled = value.trim().isNotBlank()) { Text("Guardar") } },
        dismissButton = { TextButton(dismiss) { Text("Cancelar") } }
    )
}

@Composable
internal fun Artwork(song: Song, modifier: Modifier, radius: Dp, sizePx: Int = 192) { Box(modifier.clip(RoundedCornerShape(radius)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, Modifier.size(34.dp), tint = Color.White.copy(.45f)); AsyncImage(rememberArtworkRequest(song.artworkUri, sizePx), song.album, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }

private fun songColor(song: Song): Color { val colors = listOf(Color(0xFFB51F48), Color(0xFF107B72), Color(0xFF315CA8), Color(0xFFA85813), Color(0xFF7A3E91), Color(0xFF527231)); return colors[(song.id.mod(colors.size.toLong())).toInt()] }

private fun shade(color: Color, factor: Float): Color = Color(
    red = (color.red * factor).coerceIn(0f, 1f),
    green = (color.green * factor).coerceIn(0f, 1f),
    blue = (color.blue * factor).coerceIn(0f, 1f),
    alpha = color.alpha
)
private fun formatTime(ms: Long): String { val total = ms.coerceAtLeast(0L) / 1000; return "%d:%02d".format(total / 60, total % 60) }


/**
 * TV button of the player: finds the Roku TVs of the Wi-Fi with the RMusic channel and plays
 * there; while a TV plays it shows its name and brings the music back to the phone.
 */
@Composable
private fun TvCastButton(vm: LibraryViewModel) {
    val device by vm.castDevice.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }, Modifier.size(48.dp)) {
        Icon(if (device != null) Icons.Default.CastConnected else Icons.Default.Cast,
            if (device != null) "Reproduciendo en ${device!!.name}" else "Reproducir en la TV",
            Modifier.size(22.dp), tint = if (device != null) MaterialTheme.colorScheme.primary else Color.White)
    }
    if (!open) return
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<com.rmusic.player.connect.RokuCast.Device>?>(null) }
    var message by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(round) { if (device == null) devices = com.rmusic.player.connect.RokuCast.discover(context) }
    AlertDialog(
        onDismissRequest = { open = false },
        containerColor = MaterialTheme.colorScheme.surface.copy(.70f),
        shape = RoundedCornerShape(28.dp),
        title = { Text(if (device != null) "Reproduciendo en la TV" else "Reproducir en la TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val current = device
                when {
                    current != null -> Text("La música suena en ${current.name}. Los botones del reproductor y las canciones que toques se envían a la TV.")
                    devices == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text("Buscando televisores Roku en tu Wi-Fi…")
                    }
                    devices!!.isEmpty() -> Text("No se encontró ningún Roku. Revisa que la TV y el celular estén en el mismo Wi-Fi, que el canal RMusic esté instalado y que en la TV esté permitido el control por apps móviles (Ajustes > Sistema > Configuración avanzada).")
                    else -> devices!!.forEach { tv ->
                        Surface(onClick = {
                            sending = true; message = ""
                            vm.castTo(tv) { ok ->
                                sending = false
                                if (ok) open = false else message = "La TV no respondió. Revisa que esté encendida y en el mismo Wi-Fi."
                            }
                        }, enabled = !sending, shape = RoundedCornerShape(18.dp), color = Color.White.copy(.08f), modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Icon(Icons.Default.Tv, null)
                                Text(tv.name, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (device != null) TextButton({ vm.stopCasting(); open = false }) { Text("Volver al teléfono") }
            else TextButton({ devices = null; message = ""; round++ }, enabled = devices != null && !sending) { Text("Buscar de nuevo") }
        },
        dismissButton = { TextButton({ open = false }) { Text("Cerrar") } }
    )
}
