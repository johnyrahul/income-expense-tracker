package dev.expensetracker.security

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App lock with the phone's own lock: fingerprint or face, with the PIN, pattern or password as
 * fallback. The app locks when it starts and when it comes back after more than the chosen time
 * in the background. Background Gmail sync doesn't need the app unlocked.
 */
object AppLock {
    /** Seconds in the background before locking again, and how Settings names them. */
    val TIMEOUTS = listOf(0 to "Immediately", 60 to "After 1 minute", 300 to "After 5 minutes")

    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** When the app went to the background; null while it's in front. */
    private var backgroundedAt: Long? = null
    private var started = false
    /** The PIN screen covers the app while unlocking; that isn't leaving the app. */
    private var authenticating = false

    /** Strong biometrics with the screen lock as fallback; Android 9 and 10 can't combine those, so weak there. */
    fun authenticators(): Int =
        if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** Whether the phone has a screen lock (or fingerprint/face) the app can ask for. */
    fun canUse(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(authenticators()) == BiometricManager.BIOMETRIC_SUCCESS

    /** Whether to lock, on coming to the front at [now]. */
    fun shouldLock(enabled: Boolean, firstStart: Boolean, backgroundedAt: Long?, now: Long, timeoutSec: Int): Boolean =
        enabled && (firstStart || (backgroundedAt != null && now - backgroundedAt >= timeoutSec * 1000L))

    fun onStart(context: Context, enabled: Boolean, timeoutSec: Int, now: Long = System.currentTimeMillis()) {
        // If the phone's screen lock was removed, don't shut the user out of their data.
        if (shouldLock(enabled, !started, backgroundedAt, now, timeoutSec) && canUse(context)) _locked.value = true
        started = true
        backgroundedAt = null
    }

    fun onStop(changingConfigurations: Boolean, now: Long = System.currentTimeMillis()) {
        if (!authenticating && !changingConfigurations) backgroundedAt = now
    }

    fun unlock() {
        _locked.value = false
        backgroundedAt = null
    }

    /** The app preview in recent apps is hidden while the lock is on (Android 13+). */
    fun applyRecentsPreview(activity: Activity, enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!enabled)
    }

    /** Asks for fingerprint, face or screen lock; [onError] gets the reason when it's cancelled or fails. */
    fun prompt(activity: FragmentActivity, title: String, onSuccess: () -> Unit, onError: (String) -> Unit = {}) {
        authenticating = true
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authenticating = false
                    onError(errString.toString())
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Use your fingerprint, face or screen lock")
            .setAllowedAuthenticators(authenticators())
            .build()
        prompt.authenticate(info)
    }
}
