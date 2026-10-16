@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material.ExperimentalMaterialApi::class)

package com.rmusic.player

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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyRefreshPreference(playbackUiActive)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.rmusic.player.connect.LocalConnectServer.start(applicationContext)
        intent?.data?.let { ExtensionRuntime.callback(applicationContext, it); intent.data = null }
        setContent { RMusicApp() }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.data?.let { ExtensionRuntime.callback(applicationContext, it); intent.data = null }
    }
}

private enum class Tab(val label: String) { HOME("Inicio"), SONGS("Canciones"), ALBUMS("Albumes"), DOWNLOADS("Descargas") }
private enum class PlaylistSort(val label: String) {
    MANUAL("Manual"), TITLE("Título"), ALBUM("Álbum"), RECENT("Escuchadas recientemente")
}


@Composable
fun RMusicApp() {
    val context = LocalContext.current
    var showWelcome by remember(context) { mutableStateOf(GoogleAccountManager.shouldShowWelcome(context)) }
    if (showWelcome) {
        GoogleWelcomeScreen(onContinue = { showWelcome = false })
    } else {
        RMusicContent()
    }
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
    LaunchedEffect(state.currentSong?.artworkUri, appSettings.dynamicColor, appSettings.blur) {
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
    var showSettings by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(Tab.HOME) }
    var fullPlayer by remember { mutableStateOf(false) }
    var openPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var localAlbumRequest by remember { mutableStateOf<AlbumGroup?>(null) }
    BackHandler(fullPlayer || openPlaylist != null || showSearch) {
        when { fullPlayer -> fullPlayer = false; openPlaylist != null -> openPlaylist = null; else -> showSearch = false }
    }
    BackHandler(!fullPlayer && openPlaylist == null && !showSearch && !showSettings && tab == Tab.HOME && state.currentSong != null) {
        (context as? android.app.Activity)?.moveTaskToBack(true)
    }
    val backgroundScale = animateFloatAsState(if (fullPlayer || openPlaylist != null) .975f else 1f, tween(320), label = "profundidad fondo")
    val playbackNotice = remember { SnackbarHostState() }
    LaunchedEffect(state.playbackError) {
        state.playbackError?.let { playbackNotice.showSnackbar(it, withDismissAction = true, duration = SnackbarDuration.Long) }
    }
    SharedTransitionLayout {
    RMusicBackground {
        Scaffold(modifier = Modifier.graphicsLayer { scaleX = backgroundScale.value; scaleY = backgroundScale.value }, containerColor = Color.Transparent, bottomBar = {
            Column(Modifier.navigationBarsPadding()) {
                AnimatedVisibility(visible = !fullPlayer, enter = fadeIn(tween(400)), exit = fadeOut(tween(400))) {
                    val miniVisibility = this
                    state.currentSong?.let { song ->
                        MiniPlayer(song, state, vm, accent, { fullPlayer = true }, vm::togglePlayback, vm::previous, vm::next,
                            Modifier.sharedElement(rememberSharedContentState("artwork-${song.id}"), miniVisibility, boundsTransform = { _, _ -> tween(450) }))
                    }
                }
                BottomBar(tab, accent) { tab = it; showSearch = false; localAlbumRequest = null }
            }
        }) { padding ->
            AnimatedContent(
                targetState = tab to showSearch,
                // El contenido continúa detrás de los laterales de los controles flotantes.
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
                transitionSpec = {
                    (fadeIn(tween(240)) + scaleIn(tween(240), initialScale = 1.025f)) togetherWith
                        (fadeOut(tween(190)) + scaleOut(tween(190), targetScale = .985f))
                },
                label = "secciones"
            ) {
                val searchHero = Modifier.sharedBounds(rememberSharedContentState("home-search"), this@AnimatedContent, boundsTransform = { _, _ -> tween(420) })
                if (it.second) {
                    Box(Modifier.fillMaxSize().then(searchHero)) { ExtensionMusicScreen(vm = searchVm, close = { showSearch = false }, play = { provider, track, tracks ->
                        vm.playOnlineCollection(provider, track, tracks)
                    }) }
                } else when (it.first) {
                    Tab.HOME -> OnlineHomeScreen(state, vm, searchVm, onlineVm, { showSettings = true }, { query ->
                        searchVm.query.value = query
                        searchVm.search(query)
                        showSearch = true
                    }, { item -> searchVm.openFromHome(item); showSearch = true }, searchHero,
                        { openPlaylist = it }, { album -> localAlbumRequest = album; tab = Tab.ALBUMS; showSearch = false })
                    Tab.SONGS -> SelectableSongsScreen(state, vm, permanentlyDelete)
                    Tab.ALBUMS -> AlbumsScreen(state, vm, localAlbumRequest)
                    Tab.DOWNLOADS -> DownloadsScreen(searchVm)
                }
            }
        }
        SnackbarHost(
            hostState = playbackNotice,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 142.dp)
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
            transitionSpec = {
                fadeIn(tween(320)) togetherWith fadeOut(tween(260))
            },
            label = "reproductor completo"
        ) { visible ->
            if (visible) state.currentSong?.let { song ->
                FullPlayer(song, state, vm, accent,
                    Modifier.sharedElement(rememberSharedContentState("artwork-${song.id}"), this@AnimatedContent, boundsTransform = { _, _ -> tween(450) })) { fullPlayer = false }
            }
        }
        if (showSettings) SettingsScreen(vm) { showSettings = false }
    }
    }
}

@Composable
private fun BottomBar(selected: Tab, accent: Color, change: (Tab) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = .82f),
        shape = RoundedCornerShape(34.dp),
        border = RMusicStyle.glassBorder,
        tonalElevation = 0.dp,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp).fillMaxWidth().height(66.dp)
    ) {
        Row(Modifier.padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { tab ->
                val active = tab == selected
                val tabWeight by animateFloatAsState(if (active) 1.55f else .7f, tween(220), label = "ancho de pestaña")
                val interaction = remember { MutableInteractionSource() }
                Surface(color = if (active) accent.copy(alpha = .48f) else Color.Transparent, shape = RoundedCornerShape(25.dp), modifier = Modifier.weight(tabWeight).fillMaxHeight().clickable(interactionSource = interaction, indication = null) { change(tab) }) {
                    Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 7.dp)) {
                        Icon(when (tab) { Tab.HOME -> Icons.Default.Home; Tab.SONGS -> Icons.Default.MusicNote; Tab.ALBUMS -> Icons.Default.Album; Tab.DOWNLOADS -> Icons.Default.Download }, tab.label, Modifier.size(22.dp))
                        if (active) Text(tab.label, maxLines = 1, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 5.dp))
                    }
                }
            }
        }
    }
}


@Composable
private fun SongsScreen(state: LibraryState, vm: LibraryViewModel, permanentlyDelete: (Song) -> Unit) {
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var deleteSong by remember { mutableStateOf<Song?>(null) }
    val songs = sortedSongs(state, query)
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Canciones", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box { IconButton({ menu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Ordenar", Modifier.size(28.dp)) }; DropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surface.copy(.48f), shape = RoundedCornerShape(22.dp), tonalElevation = 0.dp) { listOf(SortMode.MANUAL, SortMode.TITLE, SortMode.ALBUM, SortMode.RECENT).forEach { mode -> DropdownMenuItem(text = { Text(mode.label) }, onClick = { vm.setSort(mode); menu = false }) } } }
        }
        OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Buscar canción") }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(28.dp), colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surface, focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedBorderColor = Color.Transparent, focusedBorderColor = MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
        Text("Titulos", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 14.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) { itemsIndexed(songs, key = { _, song -> song.id }) { index, song -> SongRow(song, state, vm, songs,
            delete = { deleteSong = song }, manualOrder = state.sort == SortMode.MANUAL && query.isBlank(),
            moveUp = if (index > 0) ({ vm.moveSong(song.id, -1) }) else null,
            moveDown = if (index < songs.lastIndex) ({ vm.moveSong(song.id, 1) }) else null) } }
    }
    deleteSong?.let { song ->
        AlertDialog(
            onDismissRequest = { deleteSong = null },
            containerColor = MaterialTheme.colorScheme.surface.copy(.52f),
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(28.dp),
            titleContentColor = Color.White,
            textContentColor = Color.White.copy(alpha = .76f),
            title = { Text("Eliminar canción") },
            text = { Text("¿Quieres borrar ${song.title} permanentemente del dispositivo?") },
            confirmButton = { TextButton(onClick = { deleteSong = null; permanentlyDelete(song) }) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { deleteSong = null }) { Text("Cancelar") } }
        )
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
private fun AlbumsScreen(state: LibraryState, vm: LibraryViewModel, requestedAlbum: AlbumGroup? = null) {
    var selected by remember(requestedAlbum) { mutableStateOf(requestedAlbum) }
    val albums = remember(state.songs) { state.songs.groupBy { it.album.lowercase() }.values.map { AlbumGroup(it.first().album, it.first().artist, it) }.sortedBy { it.name } }
    BackHandler(selected != null) { selected = null }
    run {
        val selectedAlbum = selected
        if (selectedAlbum != null) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) { IconButton({ selected = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Regresar") }; Text(selectedAlbum.name, fontSize = 25.sp, fontWeight = FontWeight.Bold) }
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) { items(selectedAlbum.songs, key = { it.id }) { song -> SongRow(song, state, vm, selectedAlbum.songs) } }
            }
        } else Column(Modifier.fillMaxSize().statusBarsPadding().padding(18.dp)) {
            Text("Albumes", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 12.dp))
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(albums, key = { it.name.lowercase() }) { album -> Column(Modifier.clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { selected = album }.padding(8.dp)) { Artwork(album.songs.first(), Modifier.fillMaxWidth().aspectRatio(1f), RMusicStyle.artwork); Text(album.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 7.dp)); Text(album.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.62f), fontSize = 13.sp) } }
            }
        }
    }
}

@Composable
private fun FavoritesScreen(state: LibraryState, vm: LibraryViewModel) {
    val songs = state.songs.filter { it.id in state.favorites }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
        Text("Favoritos", fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 18.dp))
        if (songs.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Tus favoritos apareceran aqui", color = Color.White.copy(.62f)) }
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) { items(songs, key = { it.id }) { song -> SongRow(song, state, vm, songs) } }
    }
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

@Composable
private fun MiniPlayer(song: Song, state: LibraryState, vm: LibraryViewModel, accent: Color, open: () -> Unit, toggle: () -> Unit, previous: () -> Unit, next: () -> Unit, artworkModifier: Modifier = Modifier) {
    val progress by vm.playbackProgress.collectAsStateWithLifecycle()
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
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = .82f),
        shape = RoundedCornerShape(34.dp),
        border = RMusicStyle.glassBorder,
        tonalElevation = 0.dp,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp).fillMaxWidth().then(swipeModifier).clickable(onClick = open)
    ) {
        Column {
            Row(Modifier.height(70.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { Artwork(song, artworkModifier.size(54.dp), 22.dp); Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold); Text(song.artist, maxLines = 1, color = Color.White.copy(.62f)) }; IconButton(toggle, Modifier.size(44.dp)) { Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Reproducir", Modifier.size(26.dp)) }; IconButton(next, Modifier.size(44.dp)) { Icon(Icons.Default.SkipNext, "Siguiente", Modifier.size(26.dp)) } }
            Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(.18f))) { Box(Modifier.fillMaxWidth(if (progress.duration > 0) (progress.position.toFloat() / progress.duration).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(accent)) }
        }
    }
}

@Composable
private fun FullPlayer(song: Song, state: LibraryState, vm: LibraryViewModel, accent: Color, artworkModifier: Modifier = Modifier, close: () -> Unit) {
    val context = LocalContext.current
    val progress by vm.playbackProgress.collectAsStateWithLifecycle()
    var lyricsExpanded by remember(song.id) { mutableStateOf(false) }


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
        if (lyricsExpanded) lyricsExpanded = false else close()
    }
    Surface(Modifier.fillMaxSize().then(swipeModifier), color = Color.Transparent, contentColor = foreground) { RMusicBackground(forceArtworkBlur = true) {
        // Full player uses the current song cover as its own ambient layer so this remains
        // correct even when the global dynamic-color artwork is still loading.
        AsyncImage(
            model = rememberArtworkRequest(song.artworkUri, 768),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().scale(1.10f).blur(34.dp),
            contentScale = ContentScale.Crop,
            alpha = .56f
        )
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
                IconButton({ if (lyricsExpanded) lyricsExpanded = false else close() }, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cerrar", Modifier.size(24.dp)) }
                Spacer(Modifier.weight(1f))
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
                } else PlayerDownloadButton(song, state.songs)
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
            Artwork(song, artworkModifier.size(coverSize), 22.dp)
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(song.title, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(song.artist, fontSize = 20.sp, color = foreground.copy(.72f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(song.album, color = foreground.copy(.55f), maxLines = 1, overflow = TextOverflow.Ellipsis) }; IconButton({ vm.toggleFavorite(song.id) }, Modifier.size(48.dp)) { Icon(if (song.id in state.favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (song.id in state.favorites) "Quitar de favoritos" else "Agregar a favoritos", Modifier.size(26.dp), tint = if (song.id in state.favorites) Color(0xFFFF4D6D) else Color.White) } }
            Box(Modifier.fillMaxWidth().height(if (compact) 76.dp else 94.dp), contentAlignment = Alignment.Center) {
            if (state.lyrics.lines.isNotEmpty()) {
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
            Spacer(Modifier.weight(1f))
            Slider(
                value = progress.position.toFloat().coerceAtLeast(0f),
                onValueChange = { vm.seek(it.toLong()) },
                valueRange = 0f..progress.duration.toFloat().coerceAtLeast(1f),
                colors = SliderDefaults.colors(
                    thumbColor = foreground,
                    activeTrackColor = foreground,
                    inactiveTrackColor = foreground.copy(alpha = .30f)
                )
            ); Row(Modifier.fillMaxWidth()) { Text(formatTime(progress.position), fontSize = 12.sp); Spacer(Modifier.weight(1f)); Text("-${formatTime((progress.duration - progress.position).coerceAtLeast(0))}", fontSize = 12.sp) }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(vm::toggleShuffle, Modifier.size(40.dp)) {
                    Icon(Icons.Default.Shuffle, if (state.shuffleEnabled) "Desactivar aleatorio" else "Activar aleatorio", Modifier.size(22.dp), tint = foreground.copy(alpha = if (state.shuffleEnabled) 1f else .45f))
                }
                IconButton(vm::previous, Modifier.size(48.dp)) { Icon(Icons.Default.SkipPrevious, "Anterior", Modifier.size(32.dp)) }
                Surface(onClick = vm::togglePlayback, color = foreground.copy(.94f), contentColor = Color.Black, shape = CircleShape, modifier = Modifier.size(72.dp)) { Box(contentAlignment = Alignment.Center) { Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Reproducir", Modifier.size(38.dp)) } }
                IconButton(vm::next, Modifier.size(48.dp)) { Icon(Icons.Default.SkipNext, "Siguiente", Modifier.size(32.dp)) }
                IconButton(vm::cycleRepeatMode, Modifier.size(40.dp)) {
                    Icon(
                        if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        when (state.repeatMode) { Player.REPEAT_MODE_ALL -> "Repetir toda la cola"; Player.REPEAT_MODE_ONE -> "Repetir esta canción"; else -> "Activar repetición" },
                        modifier = Modifier.size(22.dp),
                        tint = foreground.copy(alpha = if (state.repeatMode == Player.REPEAT_MODE_OFF) .45f else 1f)
                    )
                }
            }
        }
        }
    } }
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
private fun PlaylistTile(playlist: Playlist, allSongs: List<Song>, open: (Playlist) -> Unit) { val songs = playlist.songIds.mapNotNull { id -> allSongs.firstOrNull { it.id == id } }; Column(Modifier.width(164.dp).height(222.dp).clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).clickable { open(playlist) }.padding(8.dp)) { PlaylistCover(songs, Modifier.size(148.dp)); Text(playlist.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp)); Text("${songs.size} canciones", color = Color.White.copy(.58f), fontSize = 12.sp) } }


@Composable
private fun PlaylistCover(songs: List<Song>, modifier: Modifier) { Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(.1f))) { if (songs.isEmpty()) Icon(Icons.Default.QueueMusic, null, Modifier.size(56.dp).align(Alignment.Center)) else Column { repeat(2) { row -> Row(Modifier.weight(1f)) { repeat(2) { col -> Artwork(songs.getOrNull(row * 2 + col) ?: songs.first(), Modifier.weight(1f).fillMaxHeight(), 0.dp) } } } } } }

@Composable
private fun EmptyPlaylistTile(create: () -> Unit) {
    Column(Modifier.width(164.dp).height(222.dp).clip(RMusicStyle.card).background(MaterialTheme.colorScheme.surface).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(onClick = create, color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(RMusicStyle.artwork), modifier = Modifier.size(148.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Add, "Nueva playlist", Modifier.size(46.dp)) }
        }
        Text("Nueva", fontSize = 17.sp, modifier = Modifier.padding(top = 7.dp))
    }
}

@Composable
private fun Artwork(song: Song, modifier: Modifier, radius: Dp) { Box(modifier.clip(RoundedCornerShape(radius)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, Modifier.size(34.dp), tint = Color.White.copy(.45f)); AsyncImage(rememberArtworkRequest(song.artworkUri, 192), song.album, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }

@Composable
private fun NameDialog(dismiss: () -> Unit, accept: (String) -> Unit) { var value by remember { mutableStateOf("") }; AlertDialog(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface.copy(.52f), tonalElevation = 0.dp, shape = RoundedCornerShape(28.dp), titleContentColor = Color.White, textContentColor = Color.White.copy(alpha = .76f), title = { Text("Crear playlist") }, text = { OutlinedTextField(value, { value = it }, placeholder = { Text("Nombre") }, singleLine = true, colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White.copy(.06f), focusedContainerColor = Color.White.copy(.10f), unfocusedBorderColor = Color.White.copy(.18f), focusedBorderColor = Color.White.copy(.48f))) }, confirmButton = { TextButton({ accept(value) }, enabled = value.isNotBlank()) { Text("Crear") } }, dismissButton = { TextButton(dismiss) { Text("Cancelar") } }) }

private fun songColor(song: Song): Color { val colors = listOf(Color(0xFFB51F48), Color(0xFF107B72), Color(0xFF315CA8), Color(0xFFA85813), Color(0xFF7A3E91), Color(0xFF527231)); return colors[(song.id.mod(colors.size.toLong())).toInt()] }

private fun shade(color: Color, factor: Float): Color = Color(
    red = (color.red * factor).coerceIn(0f, 1f),
    green = (color.green * factor).coerceIn(0f, 1f),
    blue = (color.blue * factor).coerceIn(0f, 1f),
    alpha = color.alpha
)
private fun formatTime(ms: Long): String { val total = ms.coerceAtLeast(0L) / 1000; return "%d:%02d".format(total / 60, total % 60) }
