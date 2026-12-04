package dev.expensetracker.sync

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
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
        Log.i(TAG, "authorize: requesting gmail.readonly")
        toResult(Identity.getAuthorizationClient(context).authorize(request).await())
    } catch (e: ApiException) {
        Log.w(TAG, "authorize failed: status=${e.statusCode} ${e.message}", e)
        Result.Failed(explain(e))
    } catch (e: Exception) {
        Log.w(TAG, "authorize failed", e)
        Result.Failed("Google sign-in failed: ${e.message ?: e.javaClass.simpleName}")
    }

    /** Reads the result after the user went through the sign-in/consent screen. */
    fun resultFromIntent(resultCode: Int, data: Intent?): Result {
        Log.i(TAG, "sign-in screen returned resultCode=$resultCode hasData=${data != null} extras=${data?.extras?.keySet()}")
        if (data == null) {
            return Result.Failed(
                if (resultCode == Activity.RESULT_CANCELED) {
                    "Google closed the sign-in screen without granting Gmail access (no details returned). " + LIKELY_CAUSES
                } else {
                    "Google returned no sign-in result (code $resultCode). " + LIKELY_CAUSES
                },
            )
        }
        return try {
            toResult(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
        } catch (e: ApiException) {
            Log.w(TAG, "sign-in result error: status=${e.statusCode} ${e.message}", e)
            Result.Failed(explain(e))
        } catch (e: Exception) {
            Log.w(TAG, "sign-in result error", e)
            Result.Failed("Google sign-in failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun toResult(r: AuthorizationResult): Result {
        val token = r.accessToken
        Log.i(TAG, "result: hasResolution=${r.hasResolution()} token=${token != null} scopes=${r.grantedScopes}")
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
        CommonStatusCodes.CANCELED ->
            "Sign-in was cancelled (code 16). If you didn't cancel it yourself: " + LIKELY_CAUSES
        CommonStatusCodes.NETWORK_ERROR -> "No internet connection."
        else -> "Google sign-in failed (code ${e.statusCode}): ${e.message}"
    }

    companion object {
        private const val TAG = "ExpenseTracker.Gmail"
        private const val LIKELY_CAUSES =
            "Likely causes: Advanced Protection blocks unverified apps from Gmail; a new OAuth client can take up to a few hours to start working; or your account isn't a test user in the Cloud project."
        const val GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly"
    }
}
