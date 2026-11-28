package com.rmusic.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo

@Composable internal fun DownloadsScreen(vm: ExtensionMusicViewModel, openSettings: () -> Unit) {
    val jobs by vm.jobs.collectAsStateWithLifecycle()
    val message by vm.downloadMessage.collectAsStateWithLifecycle()
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val active = jobs.filter { !it.state.isFinished }.sortedBy { if (it.state == WorkInfo.State.RUNNING) 0 else 1 }
    val finished = jobs.filter { it.state == WorkInfo.State.SUCCEEDED }
    val failed = jobs.filter { it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED }
    val visible = when (tab) { 0 -> active; 1 -> finished; else -> failed }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(18.dp, 0.dp, 18.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TabHeader("Descargas", when {
                active.isNotEmpty() -> "${active.size} en curso"
                else -> "Se guardan en Música / RMusic"
            }) { SettingsButton(openSettings) }
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RMusicStyle.card,
                color = MaterialTheme.colorScheme.surface,
                border = RMusicStyle.glassBorder
            ) {
                TabRow(selectedTabIndex = tab, containerColor = androidx.compose.ui.graphics.Color.Transparent, divider = {}) {
                    listOf("En curso" to active.size, "Descargadas" to finished.size, "Fallidas" to failed.size).forEachIndexed { index, (label, count) ->
                        Tab(selected = tab == index, onClick = { tab = index; vm.downloadMessage.value = "" }, text = { Text("$label\n$count", maxLines = 2, fontSize = 12.sp) })
                    }
                }
            }
        }
        if (message.isNotBlank()) item { RMusicNotice(message) }
        if (visible.isEmpty()) item { RMusicNotice(when (tab) { 0 -> "No hay descargas en curso."; 1 -> "Las descargas completadas aparecerán aquí."; else -> "No hay descargas fallidas ni canceladas." }) }
        items(visible, key = { it.id }) { job ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DownloadProgressCard(job, vm::cancel)
                if (tab == 2) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton({ vm.removeFailed(job.id) }) { Text("Eliminar") }
                    TextButton({ vm.retryFailed(job.id) }) { Text("Reintentar") }
                }
            }
        }
    }
}

@Composable internal fun DownloadProgressCard(job: WorkInfo, cancel: (java.util.UUID) -> Unit) {
    val percent = when (job.state) {
        WorkInfo.State.SUCCEEDED -> 100
        WorkInfo.State.FAILED -> job.outputData.getInt("percent", -1)
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> 0
        else -> job.progress.getInt("percent", -1)
    }.coerceIn(-1, 100)
    val status = when (job.state) {
        WorkInfo.State.SUCCEEDED -> "Descargada"
        WorkInfo.State.FAILED -> job.outputData.getString("status") ?: "No se pudo descargar"
        WorkInfo.State.CANCELLED -> "Cancelada"
        WorkInfo.State.RUNNING -> job.progress.getString("status") ?: "Preparando descarga…"
        else -> "En cola · esperando conexión o turno"
    }
    Surface(Modifier.fillMaxWidth(), shape = RMusicStyle.card, color = MaterialTheme.colorScheme.surface.copy(alpha = .34f), border = RMusicStyle.glassBorder) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                Text(job.tags.firstOrNull { it.startsWith("title:") }?.removePrefix("title:") ?: "Canción",
                    Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                if (percent >= 0) Text("$percent %", fontWeight = FontWeight.Bold)
                if (!job.state.isFinished) IconButton({ cancel(job.id) }) { Icon(Icons.Default.Close, "Cancelar descarga") }
            }
            if (percent >= 0) LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            else if (!job.state.isFinished) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (percent < 0 && job.state == WorkInfo.State.RUNNING) Text("Calculando porcentaje…", style = MaterialTheme.typography.bodySmall)
        }
    }
}
