package com.rmusic.player.engine

import org.json.JSONArray
import org.json.JSONObject

/** Follows object keys and array indexes; null as soon as a step is missing. */
internal fun Any?.at(vararg path: Any): Any? {
    var current: Any? = this
    for (step in path) {
        current = when {
            current is JSONObject && step is String -> current.opt(step)
            current is JSONArray && step is Int -> current.opt(step)
            else -> return null
        }
        if (current == JSONObject.NULL) return null
    }
    return current
}

internal fun Any?.obj(vararg path: Any): JSONObject? = at(*path) as? JSONObject
internal fun Any?.arr(vararg path: Any): JSONArray? = at(*path) as? JSONArray
internal fun Any?.str(vararg path: Any): String = (at(*path) as? String).orEmpty()
internal fun Any?.long(vararg path: Any): Long = when (val value = at(*path)) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull() ?: 0L
    else -> 0L
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** Every object in the tree that has [key], depth first (bounded). */
internal fun Any?.collect(key: String, out: MutableList<JSONObject> = mutableListOf(), depth: Int = 0): MutableList<JSONObject> {
    if (depth > 40 || out.size > 500) return out
    when (this) {
        is JSONObject -> {
            optJSONObject(key)?.let { out.add(it) }
            keys().forEach { name -> if (name != key) opt(name).collect(key, out, depth + 1) }
        }
        is JSONArray -> for (i in 0 until length()) opt(i).collect(key, out, depth + 1)
    }
    return out
}
