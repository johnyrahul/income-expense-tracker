package dev.expensetracker.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

/**
 * Google sign-in for Gmail read-only access, via Google Play services' Authorization API.
 * The app never sees your password; Play services hands it a short-lived access token.
 * Google matches the app to your Cloud project's Android OAuth client by package name + SHA-1.
 */
class GoogleAuth(private val context: Context) {

    sealed interface Result {
        data class Token(val accessToken: String) : Result
        /** The user must act (pick an account, consent, or sign in again). Launch this from an Activity. */
        data class NeedsUser(val pendingIntent: PendingIntent) : Result
        data class Failed(val message: String) : Result
    }

    private val request = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(GMAIL_READONLY)))
        .build()

    /** Gets a fresh access token without UI if access was granted before. */
    suspend fun authorize(): Result = try {
        toResult(Identity.getAuthorizationClient(context).authorize(request).await())
    } catch (e: ApiException) {
        Result.Failed(explain(e))
    } catch (e: Exception) {
        Result.Failed(e.message ?: e.javaClass.simpleName)
    }

    /** Reads the result after the user went through the sign-in/consent screen. */
    fun resultFromIntent(data: Intent?): Result = try {
        toResult(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
    } catch (e: ApiException) {
        Result.Failed(explain(e))
    }

    private fun toResult(r: AuthorizationResult): Result {
        val token = r.accessToken
        return when {
            r.hasResolution() && r.pendingIntent != null -> Result.NeedsUser(r.pendingIntent!!)
            token != null && r.grantedScopes.contains(GMAIL_READONLY) -> Result.Token(token)
            token != null -> Result.Failed("Gmail read access wasn't granted. Tap Sign in and tick the Gmail permission.")
            else -> Result.Failed("Google didn't return an access token.")
        }
    }

    private fun explain(e: ApiException): String = when (e.statusCode) {
        CommonStatusCodes.DEVELOPER_ERROR ->
            "Google doesn't recognise this app. Check the Android OAuth client in your Cloud project: " +
                "package dev.expensetracker and the SHA-1 of the key this build was signed with."
        CommonStatusCodes.CANCELED -> "Sign-in was cancelled."
        CommonStatusCodes.NETWORK_ERROR -> "No internet connection."
        else -> "Google sign-in failed (code ${e.statusCode}): ${e.message}"
    }

    companion object {
        const val GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly"
    }
}
