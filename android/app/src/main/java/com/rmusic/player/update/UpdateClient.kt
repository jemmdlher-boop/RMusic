package com.rmusic.player.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.rmusic.player.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

/** Version published by the RMusic server (`GET /api/app/latest`). */
data class AppRelease(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val sizeBytes: Long,
    val sha256: String,
    val publishedAt: String
)

class UpdateException(message: String, val needsLogin: Boolean = false) : IOException(message)

/**
 * Self-updater for copies installed outside Google Play.
 *
 * Every request goes over HTTPS to [BuildConfig.UPDATE_BASE_URL]. The APK is downloaded through a
 * short-lived signed link that the server only issues to an authorised account, and before it is
 * handed to [PackageInstaller] the file must match the SHA-256 the server published, carry the same
 * package name, a higher version code and a signing certificate shared with the installed app.
 */
object UpdateClient {
    private const val PREFS = "rmusic_update"
    private const val SNOOZE_MS = 24L * 60 * 60 * 1000
    private const val MAX_APK_BYTES = 300L * 1024 * 1024

    /** Result of the last PackageInstaller commit, read by the update dialog. */
    val installStatus = MutableStateFlow<String?>(null)

    val enabled: Boolean get() = BuildConfig.UPDATE_BASE_URL.startsWith("https://")

    /** Copies from Google Play must update through Play In-App Updates, never through this client. */
    fun installedFromPlay(context: Context): Boolean = runCatching {
        val installer = if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(context.packageName)
        installer == "com.android.vending"
    }.getOrDefault(false)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // The device token lives in no-backup storage so cloud backups never carry it to another phone.
    private fun tokenFile(context: Context) = File(context.noBackupFilesDir, "update_token")
    fun hasToken(context: Context) = tokenFile(context).isFile
    private fun token(context: Context) = runCatching { tokenFile(context).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    fun signOut(context: Context) { tokenFile(context).delete() }

    fun snooze(context: Context, release: AppRelease) {
        prefs(context).edit().putLong("snoozed_version", release.versionCode)
            .putLong("snoozed_until", System.currentTimeMillis() + SNOOZE_MS).apply()
    }

    private fun isSnoozed(context: Context, release: AppRelease): Boolean {
        val p = prefs(context)
        return p.getLong("snoozed_version", -1) == release.versionCode && System.currentTimeMillis() < p.getLong("snoozed_until", 0)
    }

    private fun open(url: String, method: String = "GET", body: JSONObject? = null, auth: String? = null): HttpsURLConnection {
        val parsed = URL(url)
        if (parsed.protocol != "https") throw UpdateException("El servidor de actualizaciones debe usar HTTPS.")
        return (parsed.openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "RMusic/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})")
            if (auth != null) setRequestProperty("Authorization", "Bearer $auth")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toString().toByteArray()) }
            }
        }
    }

    private fun HttpsURLConnection.json(): JSONObject {
        val code = responseCode
        val text = (if (code in 200..299) inputStream else errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val data = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        if (code == 401) throw UpdateException(data.optString("error").ifBlank { "Inicia sesión con tu cuenta de RMusic." }, needsLogin = true)
        if (code !in 200..299) throw UpdateException(data.optString("error").ifBlank { "El servidor respondió HTTP $code." })
        return data
    }

    /** Returns the newer release to announce, or null when the app is current, snoozed or the check failed. */
    suspend fun checkForUpdate(context: Context): AppRelease? = withContext(Dispatchers.IO) {
        if (!enabled || installedFromPlay(context)) return@withContext null
        runCatching {
            val connection = open("${BuildConfig.UPDATE_BASE_URL}/api/app/latest")
            try {
                if (connection.responseCode == 204) return@runCatching null
                val data = connection.json()
                AppRelease(
                    packageName = data.getString("packageName"),
                    versionCode = data.getLong("versionCode"),
                    versionName = data.getString("versionName"),
                    notes = data.optString("notes"),
                    sizeBytes = data.optLong("sizeBytes"),
                    sha256 = data.getString("sha256").lowercase(),
                    publishedAt = data.optString("publishedAt")
                )
            } finally { connection.disconnect() }
        }.getOrNull()?.takeIf {
            it.packageName == context.packageName && it.versionCode > BuildConfig.VERSION_CODE &&
                it.sha256.matches(Regex("[0-9a-f]{64}")) && !isSnoozed(context, it)
        }
    }

    /** Exchanges the account credentials for a revocable device token; the password is not stored. */
    suspend fun signIn(context: Context, email: String, password: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email.trim()).put("password", password)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".take(80))
        val connection = open("${BuildConfig.UPDATE_BASE_URL}/api/app/login", "POST", body)
        val token = try { connection.json().getString("token") } finally { connection.disconnect() }
        tokenFile(context).writeText(token)
    }

    /** Downloads the release to private storage, reporting progress in 0..1 (or -1 when the size is unknown). */
    suspend fun download(context: Context, release: AppRelease, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val token = token(context) ?: throw UpdateException("Inicia sesión con tu cuenta de RMusic.", needsLogin = true)
        val linkRequest = open("${BuildConfig.UPDATE_BASE_URL}/api/app/download-link", "POST",
            JSONObject().put("versionCode", release.versionCode), token)
        val link = try { linkRequest.json().getString("url") } catch (e: UpdateException) {
            if (e.needsLogin) signOut(context); throw e
        } finally { linkRequest.disconnect() }

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "rmusic-${release.versionCode}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(link).apply { setRequestProperty("Accept", "application/vnd.android.package-archive") }
        try {
            if (connection.responseCode != 200) throw UpdateException(when (connection.responseCode) {
                403, 410 -> "El enlace de descarga caducó. Vuelve a intentarlo."
                else -> "La descarga falló (HTTP ${connection.responseCode})."
            })
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes.takeIf { it > 0 } ?: -1L
            if (total > MAX_APK_BYTES) throw UpdateException("El archivo es demasiado grande.")
            var written = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReported = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        if (written > MAX_APK_BYTES) throw UpdateException("El archivo es demasiado grande.")
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        if (written - lastReported >= 256 * 1024) {
                            lastReported = written
                            withContext(Dispatchers.Main) { onProgress(if (total > 0) (written.toFloat() / total).coerceAtMost(1f) else -1f) }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) { onProgress(1f) }
        } catch (e: Exception) {
            target.delete()
            if (e is UpdateException || e is kotlinx.coroutines.CancellationException) throw e
            throw UpdateException("Se interrumpió la descarga. Revisa tu conexión e inténtalo de nuevo.")
        } finally { connection.disconnect() }

        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != release.sha256) {
            target.delete()
            throw UpdateException("El archivo descargado no coincide con la huella SHA-256 publicada. No se instalará.")
        }
        verifyPackage(context, target, release)
        target
    }

    private fun certificateDigests(info: PackageInfo, includeHistory: Boolean): Set<String> {
        val sha = MessageDigest.getInstance("SHA-256")
        fun hex(bytes: ByteArray) = sha.digest(bytes).joinToString("") { "%02x".format(it) }
        if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let { signing ->
            val current = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory?.takeLast(1)?.toTypedArray()
            val all = if (includeHistory && !signing.hasMultipleSigners()) signing.signingCertificateHistory else current
            return all.orEmpty().map { hex(it.toByteArray()) }.toSet()
        }
        @Suppress("DEPRECATION")
        return info.signatures.orEmpty().map { hex(it.toByteArray()) }.toSet()
    }

    private fun verifyPackage(context: Context, apk: File, release: AppRelease) {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: run { apk.delete(); throw UpdateException("El archivo descargado no es una APK válida.") }
        @Suppress("DEPRECATION")
        val archiveCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val installed = pm.getPackageInfo(context.packageName, flags)
        val problem = when {
            archive.packageName != context.packageName -> "La APK pertenece a otra aplicación."
            archiveCode != release.versionCode || archiveCode <= BuildConfig.VERSION_CODE -> "La versión de la APK no coincide con la anunciada."
            certificateDigests(archive, includeHistory = true).intersect(certificateDigests(installed, includeHistory = false)).isEmpty() ->
                "La firma de la APK no coincide con la de RMusic instalada. No se instalará."
            else -> null
        }
        if (problem != null) { apk.delete(); throw UpdateException(problem) }
    }

    /** Android requires the user to allow this app to install others ("Instalar apps desconocidas"). */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettings(context: Context) =
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${context.packageName}"))

    /** Hands the verified APK to the system installer, which always asks the user to confirm. */
    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        installStatus.value = null
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("rmusic.apk", 0, apk.length()).use { output ->
                        input.copyTo(output, 64 * 1024)
                        session.fsync(output)
                    }
                }
                val intent = Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw UpdateException("No se pudo preparar la instalación: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
