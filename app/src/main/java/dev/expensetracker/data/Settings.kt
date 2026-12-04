package dev.expensetracker.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Small key-value settings. No passwords or tokens are stored: Google Play services holds the sign-in. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // Remove the app-password login from earlier builds.
        context.deleteSharedPreferences("secure_settings")
    }

    var lastSmsScan: Long
        get() = prefs.getLong("last_sms_scan", 0)
        set(v) = prefs.edit { putLong("last_sms_scan", v) }

    var lastEmailScan: Long
        get() = prefs.getLong("last_email_scan", 0)
        set(v) = prefs.edit { putLong("last_email_scan", v) }

    var lastEmailStatus: String
        get() = prefs.getString("last_email_status", "").orEmpty()
        set(v) = prefs.edit { putString("last_email_status", v) }

    /** Set once the user has signed in with Google and granted Gmail read access. */
    var gmailAddress: String
        get() = prefs.getString("gmail_address", "").orEmpty()
        set(v) = prefs.edit { putString("gmail_address", v) }

    val gmailConnected: Boolean get() = gmailAddress.isNotBlank()

    /** True when Google needs the user to sign in again (e.g. the weekly expiry in Testing mode). */
    var gmailNeedsSignIn: Boolean
        get() = prefs.getBoolean("gmail_needs_sign_in", false)
        set(v) = prefs.edit { putBoolean("gmail_needs_sign_in", v) }

    var reminderEnabled: Boolean
        get() = prefs.getBoolean("reminder_enabled", true)
        set(v) = prefs.edit { putBoolean("reminder_enabled", v) }

    /** Minutes after midnight. Default 9:00 PM. */
    var reminderMinuteOfDay: Int
        get() = prefs.getInt("reminder_minute", 21 * 60)
        set(v) = prefs.edit { putInt("reminder_minute", v) }

    companion object {
        /** How far back the first scan looks. */
        const val INITIAL_LOOKBACK_DAYS = 180L
    }
}
