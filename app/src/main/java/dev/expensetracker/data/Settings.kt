package dev.expensetracker.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Small key-value settings. The Gmail app password is kept encrypted by [SecretStore]. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets = SecretStore(context)

    var lastSmsScan: Long
        get() = prefs.getLong("last_sms_scan", 0)
        set(v) = prefs.edit { putLong("last_sms_scan", v) }

    /** SMS messages read from the inbox so far (the whole lookback window plus newer ones). */
    var smsScannedCount: Int
        get() = prefs.getInt("sms_scanned_count", 0)
        set(v) = prefs.edit { putInt("sms_scanned_count", v) }

    /** Categories the user added from the review queue, one list per direction. */
    fun customCategories(isIncome: Boolean): List<String> =
        prefs.getString(if (isIncome) "custom_income_categories" else "custom_expense_categories", "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    fun addCustomCategory(isIncome: Boolean, name: String) {
        val list = customCategories(isIncome)
        if (list.any { it.equals(name, ignoreCase = true) }) return
        prefs.edit { putString(if (isIncome) "custom_income_categories" else "custom_expense_categories", (list + name).joinToString("\n")) }
    }

    /** When this phone stopped reading SMS (Gmail only from then on); 0 = not yet recorded. */
    var smsStoppedAt: Long
        get() = prefs.getLong("sms_stopped_at", 0)
        set(v) = prefs.edit { putLong("sms_stopped_at", v) }

    var lastEmailScan: Long
        get() = prefs.getLong("last_email_scan", 0)
        set(v) = prefs.edit { putLong("last_email_scan", v) }

    var lastEmailStatus: String
        get() = prefs.getString("last_email_status", "").orEmpty()
        set(v) = prefs.edit { putString("last_email_status", v) }

    /** When Gmail was last checked (successfully or not), and what happened. */
    var lastEmailCheckAt: Long
        get() = prefs.getLong("last_email_check_at", 0)
        set(v) = prefs.edit { putLong("last_email_check_at", v) }

    var lastEmailAdded: Int
        get() = prefs.getInt("last_email_added", 0)
        set(v) = prefs.edit { putInt("last_email_added", v) }

    var lastEmailScanned: Int
        get() = prefs.getInt("last_email_scanned", 0)
        set(v) = prefs.edit { putInt("last_email_scanned", v) }

    /** Last Gmail sign-in or sync error, shown in Settings until the next success. */
    var gmailLastError: String
        get() = prefs.getString("gmail_last_error", "").orEmpty()
        set(v) = prefs.edit { putString("gmail_last_error", v) }

    var gmailLastErrorAt: Long
        get() = prefs.getLong("gmail_last_error_at", 0)
        set(v) = prefs.edit { putLong("gmail_last_error_at", v) }

    fun recordGmailError(message: String) {
        gmailLastError = message
        gmailLastErrorAt = System.currentTimeMillis()
    }

    fun clearGmailError() {
        gmailLastError = ""
        gmailLastErrorAt = 0
    }

    /** The Gmail address alerts are read from, set once its app password worked. */
    var gmailAddress: String
        get() = prefs.getString("gmail_address", "").orEmpty()
        set(v) = prefs.edit { putString("gmail_address", v) }

    /** A Google app password (16 letters), stored encrypted. */
    var gmailAppPassword: String
        get() = secrets.get("gmail_app_password")
        set(v) = secrets.put("gmail_app_password", v)

    val gmailConnected: Boolean get() = gmailAddress.isNotBlank()

    /** True when Gmail rejected the saved app password (revoked or changed): the user must enter a new one. */
    var gmailNeedsSignIn: Boolean
        get() = prefs.getBoolean("gmail_needs_sign_in", false)
        set(v) = prefs.edit { putBoolean("gmail_needs_sign_in", v) }

    /** Which one-time Gmail re-read this phone has done (see GmailImporter). */
    var emailRescanVersion: Int
        get() = prefs.getInt("email_rescan_version", 0)
        set(v) = prefs.edit { putInt("email_rescan_version", v) }

    /** Set until a full Gmail pass re-reads emails that were stored without their body. */
    var emailBodyRefreshPending: Boolean
        get() = prefs.getBoolean("email_body_refresh_pending", false)
        set(v) = prefs.edit { putBoolean("email_body_refresh_pending", v) }

    /** Which one-time clean-up of Gmail imports this phone has done (see ExpenseTrackerApp). */
    var emailRepairVersion: Int
        get() = prefs.getInt("email_repair_version", 0)
        set(v) = prefs.edit { putInt("email_repair_version", v) }

    var smsRepairVersion: Int
        get() = prefs.getInt("sms_repair_version", 0)
        set(v) = prefs.edit { putInt("sms_repair_version", v) }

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
