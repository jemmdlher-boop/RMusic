package com.rmusic.player

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rmusic.player.data.Song
import org.json.JSONObject

@Composable
internal fun PlayerDownloadButton(song: Song, library: List<Song>) {
    val context = LocalContext.current
    val downloads: ExtensionMusicViewModel = viewModel()
    val providers by downloads.downloadProviders.collectAsStateWithLifecycle()
    val jobs by downloads.jobs.collectAsStateWithLifecycle()
    val message by downloads.message.collectAsStateWithLifecycle()
    val online = song.uri.scheme == "rmusic-online"
    val track = remember(song.uri) {
        runCatching { JSONObject(song.uri.getQueryParameter("track").orEmpty()) }.getOrNull()
    }
    val source = remember(song.uri) {
        if (online) song.uri.getQueryParameter("source").orEmpty() else ""
    }
    var downloaded by remember(song.uri) { mutableStateOf(!online) }
    var choosing by remember(song.uri) { mutableStateOf(false) }
    var feedback by remember(song.uri) { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DownloadChoice?>(null) }
    val active = remember(jobs, song.uri) {
        val history = context.getSharedPreferences("download_history", android.content.Context.MODE_PRIVATE)
        jobs.any { job ->
            !job.state.isFinished && runCatching {
                val saved = JSONObject(history.getString("request:${job.id}", null) ?: return@runCatching false)
                saved.optString("source") == source &&
                    saved.getJSONObject("track").optString("id") == track?.optString("id")
            }.getOrDefault(false)
        }
    }
    LaunchedEffect(song.uri, library, jobs.map { it.id to it.state }) {
        // The screen already owns the current library. Reusing it avoids a
        // second MediaStore scan every time the player is shown or a download
        // changes state.
        downloaded = !online || (track != null && DownloadDuplicates.exists(context, track, library))
    }
    fun enqueue(choice: DownloadChoice) {
        downloads.message.value = ""
        feedback = true
        downloads.downloadBatch(choice.songs, choice.source, choice.provider, choice.quality)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val choice = pending
        pending = null
        if (granted && choice != null) enqueue(choice)
    }
    if (choosing && track != null) DownloadChoiceDialog(listOf(track), source, providers, "best", { choosing = false }) { choice ->
        choosing = false
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pending = choice
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else enqueue(choice)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (downloaded) Text("Descargada", style = MaterialTheme.typography.labelMedium)
        else if (active) Text("En descarga", style = MaterialTheme.typography.labelMedium)
        IconButton(onClick = {
            feedback = false
            downloads.reload()
            choosing = true
        }, modifier = Modifier.size(48.dp), enabled = !downloaded && !active && track != null) {
            Icon(
                when { downloaded -> Icons.Default.CheckCircle; active -> Icons.Default.HourglassTop; else -> Icons.Default.Download },
                when { downloaded -> "Canción descargada"; active -> "Descarga en curso"; else -> "Descargar canción" }
            )
        }
    }
    if (feedback && message.isNotBlank()) AlertDialog(
        onDismissRequest = { feedback = false },
        text = { Text(message) },
        confirmButton = { TextButton({ feedback = false }) { Text("Listo") } }
    )
}
