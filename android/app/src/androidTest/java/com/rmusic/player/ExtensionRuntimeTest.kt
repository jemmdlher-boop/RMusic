package com.rmusic.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import gobackend.Gobackend
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ExtensionRuntimeTest {
    @Test fun bundledExtensionsLoadAndExecuteOnAndroid() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Keep test packages and credentials separate from the user's installation.
        val context = object : android.content.ContextWrapper(instrumentation.targetContext) {
            override fun getNoBackupFilesDir() = File(baseContext.noBackupFilesDir, "runtime-tests").apply { mkdirs() }
            override fun getCacheDir() = File(baseContext.cacheDir, "runtime-tests").apply { mkdirs() }
            override fun getFilesDir() = File(baseContext.filesDir, "runtime-tests").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences("runtime-tests-$name", mode)
        }
        val assets = instrumentation.targetContext.assets
        val catalog = assets.open("extension_repository/registry.json").use { ExtensionPackages.parseRegistry(it.readBytes()) }
        assertEquals(listOf(ExtensionRuntime.DEFAULT_PROVIDER), catalog.map { it.id })
        ExtensionRuntime.initialize(context)
        // Recover only this isolated fixture if an earlier device run disconnected.
        ExtensionRuntime.installed(context).forEach { ExtensionRuntime.remove(context, it.getString("id")) }
        for (item in catalog) {
            val bytes = assets.open("extension_repository/${java.net.URI(item.url).path.substringAfterLast('/')}").use { it.readBytes() }
            ExtensionPackages.verify(item, bytes)
            val file = File(context.cacheDir, "${item.id}.sflx").apply { writeBytes(bytes) }
            ExtensionRuntime.install(context, file, item.id)
            val loaded = ExtensionRuntime.installed(context).first { it.getString("id") == item.id }
            assertTrue("${item.id}: $loaded", loaded.optBoolean("enabled"))
            assertEquals("loaded", loaded.optString("status"))
            ExtensionRuntime.enable(context, item.id, false)
            assertFalse(ExtensionRuntime.installed(context).first { it.getString("id") == item.id }.optBoolean("enabled"))
            ExtensionRuntime.enable(context, item.id, true)
            file.delete()
        }
        val spotify = ExtensionRuntime.installed(context).first { it.getString("id") == ExtensionRuntime.DEFAULT_PROVIDER }
        assertTrue("Unified provider must appear in search", isVisibleMusicProvider(spotify))
        if (InstrumentationRegistry.getArguments().getString("browseSearch") == "true") {
            val mixed = JSONArray(Gobackend.customSearchWithExtensionJSONWithRequestID(ExtensionRuntime.DEFAULT_PROVIDER, "Junior H", DownloadSearch.options(spotify, "all"), "browse-all"))
            assertTrue(DownloadSearch.items(mixed).any { DownloadSearch.kind(it) == "artist" })
            val albums = DownloadSearch.items(JSONArray(Gobackend.customSearchWithExtensionJSONWithRequestID(ExtensionRuntime.DEFAULT_PROVIDER, "Junior H", DownloadSearch.options(spotify, "albums"), "browse-albums")))
            assertTrue(albums.isNotEmpty())
            val details = org.json.JSONObject(Gobackend.getProviderMetadataJSON(ExtensionRuntime.DEFAULT_PROVIDER, "album", albums.first().getString("id")))
            assertTrue(DownloadSearch.detailItems(details).any { DownloadSearch.kind(it) == "track" })
        }
        assertTrue(spotify.optBoolean("has_download_provider"))
        assertTrue(spotify.optBoolean("has_metadata_provider"))
        if (InstrumentationRegistry.getArguments().getString("liveSearch") == "true") {
            var successful = 0
            val report = mutableListOf<String>()
            for (item in catalog) {
                val outcome = try {
                    val provider = ExtensionRuntime.installed(context).first { it.getString("id") == item.id }
                    val tracks = JSONArray(Gobackend.customSearchWithExtensionJSONWithRequestID(item.id, "Daft Punk", ExtensionRuntime.searchOptions(provider, 5), "smoke-${item.id}"))
                    if (tracks.length() > 0) successful++
                    "${item.id}: ${tracks.length()} resultados"
                } catch (e: Exception) { "${item.id}: ${e.message?.take(250)}" }
                report.add(outcome)
                android.util.Log.i("RMusicEngineTest", outcome)
            }
            File(context.noBackupFilesDir, "live-search.txt").writeText(report.joinToString("\n"))
            assertTrue("No provider returned search results: $report", successful > 0)
        }
        val audio = File(context.cacheDir, "engine-test.wav")
        val session = FFmpegKit.executeWithArguments(arrayOf("-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=0.1", audio.absolutePath))
        assertTrue("FFmpeg cannot run on device", ReturnCode.isSuccess(session.returnCode))
        audio.delete()
        if (InstrumentationRegistry.getArguments().getString("liveDownload") == "true") {
            val provider = ExtensionRuntime.installed(context).first { it.getString("id") == ExtensionRuntime.DEFAULT_PROVIDER }
            val tracks = JSONArray(Gobackend.customSearchWithExtensionJSONWithRequestID(ExtensionRuntime.DEFAULT_PROVIDER, "Daft Punk Get Lucky", ExtensionRuntime.searchOptions(provider, 5), "download-smoke"))
            assertTrue(tracks.length() > 0)
            val track = tracks.getJSONObject(0)
            val directory = File(context.noBackupFilesDir, "download-smoke").apply { mkdirs() }
            try {
                val request = ExtensionRuntime.downloadRequest(ExtensionRuntime.DEFAULT_PROVIDER, ExtensionRuntime.DEFAULT_PROVIDER, track, "best", directory, "test-download")
                val result = org.json.JSONObject(Gobackend.downloadWithExtensionsJSON(request.toString()))
                assertTrue(result.optString("error"), result.optBoolean("success"))
                val file = File(result.getString("file_path")).canonicalFile
                assertTrue(file.toPath().startsWith(directory.canonicalFile.toPath()))
                assertTrue(file.length() > 0)
                val media = com.antonkarpenko.ffmpegkit.FFprobeKit.getMediaInformation(file.absolutePath).mediaInformation
                assertTrue(media != null && media.streams.any { it.type == "audio" })
                android.util.Log.i("RMusicEngineTest", "Spotify + YouTube: descarga real y audio verificados (${file.length()} bytes)")
            } finally {
                if (directory.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile) directory.deleteRecursively()
            }
        }
        for (item in catalog) ExtensionRuntime.remove(context, item.id)
        assertTrue(ExtensionRuntime.installed(context).isEmpty())
    }
}
