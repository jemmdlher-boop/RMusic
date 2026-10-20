package com.rmusic.player.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.rmusic.player.BuildConfig
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException

data class GoogleAccountProfile(
    val accountKey: String,
    val email: String,
    val displayName: String,
    val photoUrl: String?
)

/** Google account access through Android Credential Manager.
 * The short-lived ID token is never persisted. Only profile fields and a
 * one-way account key are kept locally for the RMusic sync record. */
object GoogleAccountManager {
    private const val PREFS = "rmusic_google_account"
    private const val KEY_ACCOUNT = "account_key"
    private const val KEY_EMAIL = "email"
    private const val KEY_NAME = "name"
    private const val KEY_PHOTO = "photo"
    private const val ONBOARDING_PREFS = "rmusic_onboarding"
    private const val KEY_WELCOME_COMPLETE = "google_welcome_completed"

    val configured: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    fun shouldShowWelcome(context: Context): Boolean = current(context) == null &&
        !context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WELCOME_COMPLETE, false)

    fun completeWelcome(context: Context) {
        context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WELCOME_COMPLETE, true).apply()
    }

    fun current(context: Context): GoogleAccountProfile? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val accountKey = prefs.getString(KEY_ACCOUNT, null)?.takeIf(String::isNotBlank) ?: return null
        return GoogleAccountProfile(
            accountKey = accountKey,
            email = prefs.getString(KEY_EMAIL, "").orEmpty(),
            displayName = prefs.getString(KEY_NAME, "").orEmpty(),
            photoUrl = prefs.getString(KEY_PHOTO, null)
        )
    }

    suspend fun signIn(activity: Activity): Result<GoogleAccountProfile> = try {
        check(configured) { "Falta configurar GOOGLE_WEB_CLIENT_ID para RMusic." }
        val nonce = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        // This is an explicit button flow, so allow choosing or adding an
        // account even after the user previously dismissed the account sheet.
        val googleOption = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID)
            .setNonce(nonce)
            .build()
        val response = CredentialManager.create(activity).getCredential(
            activity,
            GetCredentialRequest.Builder().addCredentialOption(googleOption).build()
        )
        val custom = response.credential as? CustomCredential
            ?: error("Google no devolvió una cuenta compatible.")
        check(custom.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL ||
            custom.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL) {
            "La credencial recibida no pertenece a Google."
        }
        val credential = GoogleIdTokenCredential.createFrom(custom.data)
        val email = credential.id
        // googleid 1.1.1 exposes the email as `id`. Read `sub` only to create
        // the local one-way account key; the token itself is never stored.
        val stableId = tokenSubject(credential.idToken) ?: email
        val profile = GoogleAccountProfile(
            accountKey = sha256(stableId),
            email = email,
            displayName = credential.displayName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore('@').ifBlank { "Cuenta de Google" },
            photoUrl = credential.profilePictureUri?.toString()
        )
        val appContext = activity.applicationContext
        // Verify the Google token on the server before creating an account session.
        AccountCloud.signIn(appContext, credential.idToken)
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACCOUNT, profile.accountKey)
            .putString(KEY_EMAIL, profile.email)
            .putString(KEY_NAME, profile.displayName)
            .putString(KEY_PHOTO, profile.photoUrl)
            .apply()
        completeWelcome(appContext)
        Result.success(profile)
    } catch (cause: CancellationException) {
        // Cancelling the screen's coroutine must release its loading state,
        // not be converted into a normal sign-in error after it is disposed.
        throw cause
    } catch (cause: GetCredentialCancellationException) {
        Result.failure(AccountAccessCancelled())
    } catch (cause: Exception) {
        Result.failure(cause)
    }

    suspend fun signOut(context: Context) {
        // Logging out must not make a completed first-run welcome reappear.
        completeWelcome(context)
        AccountCloud.signOut(context)
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } finally {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }

    fun syncAccountKey(context: Context): String? = current(context)?.accountKey

    fun errorMessage(error: Throwable): String = when {
        !configured -> "El acceso con Google todavía no está disponible en esta versión."
        error is AccountAccessCancelled -> "Inicio de sesión cancelado. Puedes intentarlo de nuevo."
        error is AccountCloudException -> error.message ?: "No se pudo conectar la cuenta con RMusic."
        error is NoCredentialException -> "No se pudo elegir una cuenta. Comprueba tu cuenta de Google en el teléfono y vuelve a intentarlo."
        error is GetCredentialProviderConfigurationException || error is GetCredentialUnsupportedException ->
            "Para iniciar sesión, actualiza Servicios de Google Play y vuelve a intentarlo."
        error is GoogleIdTokenParsingException -> "No se pudo leer la respuesta de Google. Vuelve a intentarlo."
        else -> "No se pudo iniciar sesión con Google. Comprueba tu conexión y vuelve a intentarlo."
    }

    private fun tokenSubject(idToken: String): String? = runCatching {
        val payload = idToken.split('.').getOrNull(1) ?: return null
        val decoded = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        JSONObject(String(decoded, Charsets.UTF_8)).optString("sub").takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        .take(32)
}

class AccountAccessCancelled : Exception("Inicio de sesión cancelado.")

/** Compose can supply a themed wrapper instead of the Activity itself. */
internal tailrec fun Context.googleSignInActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext !== this) baseContext.googleSignInActivity() else null
    else -> null
}
