package com.rmusic.player.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.rmusic.player.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Account traffic always goes to HTTPS, never to an unauthenticated LAN peer. */
object AccountCloud {
    val revision = MutableStateFlow(0)
    private const val ALIAS = "rmusic_cloud_session_v1"
    private fun prefs(context: Context) = context.getSharedPreferences("rmusic_account_cloud", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun session(context: Context): JSONObject? = runCatching {
        val bytes = Base64.decode(prefs(context).getString("session", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
    }.getOrNull()
    fun connected(context: Context): Boolean = session(context)?.let {
        it.optLong("expiresAt", 0) > System.currentTimeMillis() &&
            it.optJSONObject("profile")?.optString("accountKey") == GoogleAccountManager.syncAccountKey(context)
    } == true
    suspend fun signIn(context: Context, idToken: String) = withContext(Dispatchers.IO) {
        val result = request(context, "google", "POST", JSONObject().put("idToken", idToken).put("label", "RMusic Android"), false)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.iv + cipher.doFinal(result.toString().toByteArray(Charsets.UTF_8))
        check(prefs(context).edit().putString("session", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
        revision.value++
    }
    suspend fun signOut(context: Context) = withContext(Dispatchers.IO) {
        try { if (connected(context)) request(context, "logout", "POST", JSONObject()) } catch (_: Exception) { }
        finally { prefs(context).edit().clear().commit(); revision.value++ }
    }
    suspend fun approve(context: Context, code: String): String = withContext(Dispatchers.IO) {
        request(context, "approve", "POST", JSONObject().put("userCode", code)).optString("label", "Dispositivo")
    }
    internal fun request(context: Context, action: String, method: String = "GET", body: JSONObject? = null, authenticated: Boolean = true,
        expectedAccount: String? = null): JSONObject {
        val base = BuildConfig.RMUSIC_CLOUD_URL.trimEnd('/')
        check(base.startsWith("https://")) { "Falta configurar el servicio de cuentas de RMusic." }
        val connection = URL("$base/api/account/$action").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8_000; connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            if (authenticated) {
                val saved = session(context) ?: error("Vuelve a iniciar sesión con Google para activar la sincronización.")
                if (expectedAccount != null) check(saved.optJSONObject("profile")?.optString("accountKey") == expectedAccount) { "La cuenta cambió; se canceló esta sincronización." }
                connection.setRequestProperty("Authorization", "Bearer ${saved.getString("token")}")
            }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val result = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            if (status !in 200..299) throw AccountCloudException(result.optString("error").ifBlank {
                "El servicio de cuentas no está disponible (HTTP $status). Tu biblioteca local se conserva."
            })
            return result
        } finally { connection.disconnect() }
    }
}

class AccountCloudException(message: String) : java.io.IOException(message)
