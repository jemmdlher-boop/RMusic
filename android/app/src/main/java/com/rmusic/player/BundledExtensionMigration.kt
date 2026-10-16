package com.rmusic.player

import android.content.Context
import android.util.AtomicFile
import gobackend.Gobackend
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Runs on the engine's IO thread, including upgrades of an existing installation. */
internal object BundledExtensionMigration {
    private fun installed(): List<JSONObject> {
        val raw = JSONArray(Gobackend.getInstalledExtensions())
        return (0 until raw.length()).map { raw.getJSONObject(it) }
    }

    fun apply(context: Context) {
        val item = ExtensionPackages.bundled(context).single()
        val prefs = context.getSharedPreferences("rmusic_extension_migration", Context.MODE_PRIVATE)
        if (prefs.getString("bundled_sha256", "") == item.sha256) return

        // Verify and successfully activate the replacement before removing anything.
        val bytes = context.assets.open("extension_repository/${item.id}.sflx").use { it.readBytes() }
        ExtensionPackages.verify(item, bytes)
        val directory = File(context.filesDir, "extensions").apply { mkdirs() }
        val path = File(directory, "${item.id}.sflx")
        val archive = AtomicFile(path)
        val output = archive.startWrite()
        try { output.write(bytes); archive.finishWrite(output) }
        catch (error: Exception) { archive.failWrite(output); throw error }

        val previous = installed().firstOrNull { it.optString("id") == item.id }
        if (previous == null) Gobackend.loadExtensionFromPath(path.absolutePath)
        else if (previous.optString("version") != item.version) Gobackend.upgradeExtensionFromPath(path.absolutePath)
        Gobackend.setExtensionEnabledByID(item.id, true)
        check(installed().any { it.optString("id") == item.id && it.optBoolean("enabled") && it.optString("status") == "loaded" }) {
            "No se pudo activar Spotify Web + YouTube Music. Las extensiones anteriores se conservaron."
        }

        installed().filter { it.optString("id") != item.id }.forEach { extension ->
            val id = extension.getString("id")
            require(id.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")))
            Gobackend.removeExtensionByID(id)
        }
        // Remove only old package archives/receipts from the private package directory.
        // Downloaded songs, playlists and the music library live elsewhere.
        directory.listFiles().orEmpty().filter { file ->
            file.isFile && file.name !in setOf("${item.id}.sflx", "${item.id}.json") &&
                listOf(".sflx", ".sflx.bak", ".json").any { file.name.endsWith(it) }
        }.forEach { check(it.delete()) { "No se pudo retirar un paquete anterior" } }
        File(directory, "${item.id}.json").writeText(JSONObject()
            .put("id", item.id).put("version", item.version).put("sha256", item.sha256).toString())
        File(context.cacheDir, "extension-registry.json").delete()
        settingsPreferences(context).edit().putString("search_provider", item.id)
            .remove("backup_extensions").apply()
        check(prefs.edit().putString("bundled_sha256", item.sha256).commit()) {
            "No se pudo guardar la configuración de la nueva extensión"
        }
    }
}
