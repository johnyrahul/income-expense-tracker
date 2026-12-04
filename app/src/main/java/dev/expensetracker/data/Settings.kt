package dev.expensetracker.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Small key-value settings. The Gmail app password is kept in Keystore-backed encrypted storage. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "secure_settings",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    var lastSmsScan: Long
        get() = prefs.getLong("last_sms_scan", 0)
        set(v) = prefs.edit { putLong("last_sms_scan", v) }

    var lastEmailScan: Long
        get() = prefs.getLong("last_email_scan", 0)
        set(v) = prefs.edit { putLong("last_email_scan", v) }

    var lastEmailStatus: String
        get() = prefs.getString("last_email_status", "").orEmpty()
        set(v) = prefs.edit { putString("last_email_status", v) }

    var gmailAddress: String
        get() = prefs.getString("gmail_address", "").orEmpty()
        set(v) = prefs.edit { putString("gmail_address", v) }

    var gmailAppPassword: String
        get() = secure.getString("gmail_app_password", "").orEmpty()
        set(v) = secure.edit { putString("gmail_app_password", v) }

    val gmailConfigured: Boolean get() = gmailAddress.isNotBlank() && gmailAppPassword.isNotBlank()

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
