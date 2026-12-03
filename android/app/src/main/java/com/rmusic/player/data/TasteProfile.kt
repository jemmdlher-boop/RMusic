package com.rmusic.player.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * The listener's own taste, learned on the phone (never sent anywhere): a score per artist.
 *
 * - Artists picked on the welcome screen start high (and never drop below a floor while picked).
 * - A song heard to the end adds to its artists; one skipped in its first seconds takes a little.
 * - Marking a favorite and downloading add more; un-marking takes it back.
 * - Everything fades slowly (about half in six weeks), so the profile follows what the person
 *   listens to now, not what they liked a year ago.
 * The first credited artist of a song counts fully, the others (collaborations) half.
 */
internal object TasteProfile {
    private const val PREFS = "rmusic_taste"
    private const val KEY = "artists"
    private const val PICKED_FLOOR = 12.0
    private const val PICK_SCORE = 20.0
    private const val DAILY_FADE = 0.984        // ≈ half in 43 days
    private const val MAX_ARTISTS = 400

    data class Artist(val key: String, val name: String, val id: String, val image: String, val score: Double, val picked: Boolean)

    private val lock = Any()

    fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        .lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // ---------------------------------------------------------------- storage

    private fun load(context: Context): MutableMap<String, Artist> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = runCatching { JSONArray(prefs.getString(KEY, "[]")) }.getOrDefault(JSONArray())
        val days = (System.currentTimeMillis() - prefs.getLong("faded_at", System.currentTimeMillis())) / 86_400_000.0
        val fade = if (days > 0) Math.pow(DAILY_FADE, days) else 1.0
        val result = linkedMapOf<String, Artist>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val picked = item.optBoolean("picked")
            var score = item.optDouble("score", 0.0) * fade
            if (picked) score = maxOf(score, PICKED_FLOOR)
            val key = item.optString("key").ifBlank { normalize(item.optString("name")) }
            if (key.isBlank()) continue
            result[key] = Artist(key, item.optString("name"), item.optString("id"), item.optString("image"), score, picked)
        }
        return result
    }

    private fun save(context: Context, artists: Map<String, Artist>) {
        val kept = artists.values.filter { it.picked || it.score > 0.05 }.sortedByDescending { it.score }.take(MAX_ARTISTS)
        val array = JSONArray()
        kept.forEach { array.put(JSONObject().put("key", it.key).put("name", it.name).put("id", it.id)
            .put("image", it.image).put("score", it.score).put("picked", it.picked)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString())
            .putLong("faded_at", System.currentTimeMillis()).apply()
    }

    private fun change(context: Context, block: (MutableMap<String, Artist>) -> Unit) = synchronized(lock) {
        val artists = load(context)
        block(artists)
        save(context, artists)
    }

    private fun add(artists: MutableMap<String, Artist>, name: String, points: Double, id: String = "", image: String = "") {
        val key = normalize(name)
        if (key.isBlank() || key == "artista desconocido" || key == "unknown") return
        val old = artists[key]
        artists[key] = Artist(key, old?.name?.takeIf { it.isNotBlank() } ?: name.trim(), id.ifBlank { old?.id.orEmpty() },
            image.ifBlank { old?.image.orEmpty() }, ((old?.score ?: 0.0) + points).coerceAtLeast(if (old?.picked == true) PICKED_FLOOR else 0.0),
            old?.picked == true)
    }

    // ---------------------------------------------------------------- what the person does

    /** Credited artists of a song: "A, B feat. C" → [A, B, C]. */
    fun credits(artist: String): List<String> = artist.split(Regex("\\s*(?:,|&|/|;|\\s(?:x|y|con|and|feat\\.?|ft\\.?|featuring)\\s)\\s*", RegexOption.IGNORE_CASE))
        .map { it.trim() }.filter { it.isNotBlank() }

    private fun spread(artists: MutableMap<String, Artist>, artist: String, points: Double) {
        credits(artist).forEachIndexed { index, name -> add(artists, name, if (index == 0) points else points / 2) }
    }

    /** A song ended or was left: [heard] is the share of it that played (0..1). */
    fun recordListen(context: Context, artist: String, heard: Double) {
        if (artist.isBlank()) return
        val points = when {
            heard < 0.25 -> -0.6      // skipped early: a little less of this
            heard < 0.7 -> 0.6
            else -> 1.5               // heard to the end
        }
        change(context) { spread(it, artist, points) }
    }

    fun recordFavorite(context: Context, artist: String, added: Boolean) = change(context) { spread(it, artist, if (added) 3.0 else -3.0) }

    fun recordDownload(context: Context, artist: String) = change(context) { spread(it, artist, 2.0) }

    // ---------------------------------------------------------------- welcome screen

    fun onboarded(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("onboarded", false)

    fun markOnboarded(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
    }

    fun picked(context: Context): List<Artist> = synchronized(lock) { load(context).values.filter { it.picked } }

    /** The artists chosen on the welcome screen (Spotify artist items: id, name, image_url). */
    fun setPicked(context: Context, chosen: List<JSONObject>) = change(context) { artists ->
        val keys = chosen.map { normalize(it.optString("name")) }.toSet()
        // Artists no longer chosen keep only what listening gave them.
        artists.replaceAll { _, artist -> if (artist.picked && artist.key !in keys) artist.copy(picked = false, score = (artist.score - PICK_SCORE).coerceAtLeast(0.0)) else artist }
        chosen.forEach { item ->
            val name = item.optString("name")
            val key = normalize(name)
            val old = artists[key]
            artists[key] = Artist(key, name, item.optString("id").ifBlank { old?.id.orEmpty() },
                item.optString("image_url").ifBlank { item.optString("cover_url") }.ifBlank { old?.image.orEmpty() },
                if (old?.picked == true) old.score else (old?.score ?: 0.0) + PICK_SCORE, true)
        }
    }

    /** Spotify id and photo of an artist known only by name. */
    fun attach(context: Context, name: String, id: String, image: String) = change(context) { artists ->
        val key = normalize(name)
        artists[key]?.let { artists[key] = it.copy(id = id, image = image.ifBlank { it.image }) }
    }

    /** The artists that weigh most in the profile right now. */
    fun top(context: Context, count: Int): List<Artist> = synchronized(lock) {
        load(context).values.filter { it.score > 0.5 }.sortedByDescending { it.score }.take(count)
    }

    /** Everything the profile knows, for leaving out artists the person already has. */
    fun knownKeys(context: Context): Set<String> = synchronized(lock) { load(context).keys }
}
