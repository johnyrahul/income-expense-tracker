package dev.expensetracker.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Small key-value settings. Gmail app passwords are kept encrypted by [SecretStore]. */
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

    /** Whether the transactions imported from SMS were removed (Gmail is the only source). */
    var smsDataRemoved: Boolean
        get() = prefs.getBoolean("sms_data_removed", false)
        set(v) = prefs.edit { putBoolean("sms_data_removed", v) }

    /** When any Gmail account was last checked (successfully or not), for "check when stale". */
    var lastEmailCheckAt: Long
        get() = prefs.getLong("last_email_check_at", 0)
        set(v) = prefs.edit { putLong("last_email_check_at", v) }

    /** The Gmail addresses alerts are read from, each added once its app password worked. */
    val gmailAccounts: List<String>
        get() {
            migrateSingleGmailAccount()
            return prefs.getString("gmail_accounts", "").orEmpty().split('\n').filter { it.isNotBlank() }
        }

    val gmailConnected: Boolean get() = gmailAccounts.isNotEmpty()

    /** Some account can be synced: connected and its app password not rejected. */
    val gmailCanSync: Boolean get() = gmailAccounts.any { !gmail(it).needsSignIn }

    fun gmail(address: String) = GmailAccount(address)

    fun addGmailAccount(address: String) {
        val list = gmailAccounts
        if (list.any { it.equals(address, ignoreCase = true) }) return
        prefs.edit { putString("gmail_accounts", (list + address).joinToString("\n")) }
    }

    /** Forgets an account: its address, its app password and where its scans got to. */
    fun removeGmailAccount(address: String) {
        val a = gmail(address)
        a.appPassword = ""
        prefs.edit {
            putString("gmail_accounts", gmailAccounts.filterNot { it.equals(address, ignoreCase = true) }.joinToString("\n"))
            ACCOUNT_KEYS.forEach { remove(a.key(it)) }
        }
    }

    /** One Gmail account's app password (stored encrypted) and sync state. */
    inner class GmailAccount(val address: String) {
        internal fun key(name: String) = "$name:${address.lowercase()}"

        /** A Google app password (16 letters), stored encrypted. */
        var appPassword: String
            get() = secrets.get(key("gmail_app_password"))
            set(v) = secrets.put(key("gmail_app_password"), v)

        /** When the last complete pass started; the next one reads from (a little before) here. */
        var lastScan: Long
            get() = prefs.getLong(key("last_email_scan"), 0)
            set(v) = prefs.edit { putLong(key("last_email_scan"), v) }

        /**
         * Where the last complete pass got to in All Mail: its UIDVALIDITY and UIDNEXT. The next
         * sync asks only for emails added since (UIDs only grow), instead of searching by date.
         * 0 when unknown; then the date window is searched.
         */
        var uidValidity: Long
            get() = prefs.getLong(key("gmail_uid_validity"), 0)
            set(v) = prefs.edit { putLong(key("gmail_uid_validity"), v) }

        var uidNext: Long
            get() = prefs.getLong(key("gmail_uid_next"), 0)
            set(v) = prefs.edit { putLong(key("gmail_uid_next"), v) }

        /** The name of the account's All Mail folder (it depends on the account's language), once found. */
        var allMailFolder: String
            get() = prefs.getString(key("gmail_all_mail"), "").orEmpty()
            set(v) = prefs.edit { putString(key("gmail_all_mail"), v) }

        /** Which one-time pass over past card statement emails this account has had. */
        var statementScanVersion: Int
            get() = prefs.getInt(key("statement_scan_version"), 0)
            set(v) = prefs.edit { putInt(key("statement_scan_version"), v) }

        /** Which one-time pass over past investment platform emails (Wint Wealth) this account has had. */
        var platformScanVersion: Int
            get() = prefs.getInt(key("platform_scan_version"), 0)
            set(v) = prefs.edit { putInt(key("platform_scan_version"), v) }

        var needsSignIn: Boolean
            get() = prefs.getBoolean(key("gmail_needs_sign_in"), false)
            set(v) = prefs.edit { putBoolean(key("gmail_needs_sign_in"), v) }

        var status: String
            get() = prefs.getString(key("last_email_status"), "").orEmpty()
            set(v) = prefs.edit { putString(key("last_email_status"), v) }

        var lastCheckAt: Long
            get() = prefs.getLong(key("last_email_check_at"), 0)
            set(v) = prefs.edit { putLong(key("last_email_check_at"), v) }

        var lastAdded: Int
            get() = prefs.getInt(key("last_email_added"), 0)
            set(v) = prefs.edit { putInt(key("last_email_added"), v) }

        var lastScanned: Int
            get() = prefs.getInt(key("last_email_scanned"), 0)
            set(v) = prefs.edit { putInt(key("last_email_scanned"), v) }

        /** Last sign-in or sync error, shown in Settings until the next success. */
        var lastError: String
            get() = prefs.getString(key("gmail_last_error"), "").orEmpty()
            set(v) = prefs.edit { putString(key("gmail_last_error"), v) }

        var lastErrorAt: Long
            get() = prefs.getLong(key("gmail_last_error_at"), 0)
            set(v) = prefs.edit { putLong(key("gmail_last_error_at"), v) }

        fun recordError(message: String) {
            lastError = message
            lastErrorAt = System.currentTimeMillis()
        }

        fun clearError() {
            lastError = ""
            lastErrorAt = 0
        }
    }

    /**
     * Earlier versions kept one account under unscoped keys ("gmail_address", "last_email_scan"):
     * moves it into the list, with its password and scan state, so it carries on where it was.
     */
    private fun migrateSingleGmailAccount() {
        val old = prefs.getString("gmail_address", "").orEmpty()
        if (old.isBlank()) return
        val a = GmailAccount(old)
        secrets.get("gmail_app_password").takeIf { it.isNotEmpty() }?.let { a.appPassword = it }
        secrets.put("gmail_app_password", "")
        prefs.edit {
            if (prefs.getString("gmail_accounts", "").isNullOrBlank()) putString("gmail_accounts", old)
            putLong(a.key("last_email_scan"), prefs.getLong("last_email_scan", 0))
            putBoolean(a.key("gmail_needs_sign_in"), prefs.getBoolean("gmail_needs_sign_in", false))
            putString(a.key("last_email_status"), prefs.getString("last_email_status", "").orEmpty())
            putLong(a.key("last_email_check_at"), prefs.getLong("last_email_check_at", 0))
            putInt(a.key("last_email_added"), prefs.getInt("last_email_added", 0))
            putInt(a.key("last_email_scanned"), prefs.getInt("last_email_scanned", 0))
            putString(a.key("gmail_last_error"), prefs.getString("gmail_last_error", "").orEmpty())
            putLong(a.key("gmail_last_error_at"), prefs.getLong("gmail_last_error_at", 0))
            listOf("gmail_address", "last_email_scan", "gmail_needs_sign_in", "last_email_status", "last_email_added",
                "last_email_scanned", "gmail_last_error", "gmail_last_error_at").forEach { remove(it) }
        }
    }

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

    var statementRepairVersion: Int
        get() = prefs.getInt("statement_repair_version", 0)
        set(v) = prefs.edit { putInt("statement_repair_version", v) }

    /** Which one-time merge of Gmail transactions stored twice this phone has done (see ExpenseTrackerApp). */
    var duplicateRepairVersion: Int
        get() = prefs.getInt("duplicate_repair_version", 0)
        set(v) = prefs.edit { putInt("duplicate_repair_version", v) }

    /** Which one-time clean-up of detected accounts this phone has done (see Maintenance). */
    var accountRepairVersion: Int
        get() = prefs.getInt("account_repair_version", 0)
        set(v) = prefs.edit { putInt("account_repair_version", v) }

    var smsRepairVersion: Int
        get() = prefs.getInt("sms_repair_version", 0)
        set(v) = prefs.edit { putInt("sms_repair_version", v) }

    /** Appearance: 0 = use the phone's setting, 1 = light, 2 = dark (ThemeMode ordinal). */
    var themeMode: Int
        get() = prefs.getInt("theme_mode", 0)
        set(v) = prefs.edit { putInt("theme_mode", v) }

    /** Reminders for unpaid credit card bills (3 days before and on the due day). */
    var billRemindersEnabled: Boolean
        get() = prefs.getBoolean("bill_reminders_enabled", true)
        set(v) = prefs.edit { putBoolean("bill_reminders_enabled", v) }

    /** Notify when a category reaches 80% of its budget and when it goes over. */
    var budgetAlertsEnabled: Boolean
        get() = prefs.getBoolean("budget_alerts_enabled", true)
        set(v) = prefs.edit { putBoolean("budget_alerts_enabled", v) }

    /** Budget alerts already sent, as Budgets.alertKey()s, so each goes once per month. */
    var budgetAlertsSent: Set<String>
        get() = prefs.getStringSet("budget_alerts_sent", emptySet())!!.toSet()
        set(v) = prefs.edit { putStringSet("budget_alerts_sent", v) }

    /** Smart suggestions from the phone's on-device AI (Gemini Nano). On by default; hidden where unsupported. */
    var smartSuggestionsEnabled: Boolean
        get() = prefs.getBoolean("smart_suggestions_enabled", true)
        set(v) = prefs.edit { putBoolean("smart_suggestions_enabled", v) }

    /** The newest transaction id when smart suggestions first ran: only later ones are checked. -1 = not run yet. */
    var aiFirstTxnId: Long
        get() = prefs.getLong("ai_first_txn_id", -1)
        set(v) = prefs.edit { putLong("ai_first_txn_id", v) }

    /** The on-device model's name (from AICore) when last seen, and since when; shows when the phone updates it. */
    var aiModelName: String?
        get() = prefs.getString("ai_model_name", null)
        set(v) = prefs.edit { putString("ai_model_name", v) }
    var aiModelSince: Long
        get() = prefs.getLong("ai_model_since", 0)
        set(v) = prefs.edit { putLong("ai_model_since", v) }
    /** The model it replaced, when the phone updated it ("" = none seen yet). */
    var aiModelPrevious: String
        get() = prefs.getString("ai_model_previous", "").orEmpty()
        set(v) = prefs.edit { putString("ai_model_previous", v) }
    /** Size of the last model download, in bytes (0 = not downloaded through the app). */
    var aiModelBytes: Long
        get() = prefs.getLong("ai_model_bytes", 0)
        set(v) = prefs.edit { putLong("ai_model_bytes", v) }

    /** Ask for the phone's fingerprint, face or screen lock when opening the app. Off by default. */
    var appLockEnabled: Boolean
        get() = prefs.getBoolean("app_lock_enabled", false)
        set(v) = prefs.edit { putBoolean("app_lock_enabled", v) }

    /** How long the app may stay in the background before it locks again, in seconds. */
    var appLockTimeoutSec: Int
        get() = prefs.getInt("app_lock_timeout_sec", 60)
        set(v) = prefs.edit { putInt("app_lock_timeout_sec", v) }

    var reminderEnabled: Boolean
        get() = prefs.getBoolean("reminder_enabled", true)
        set(v) = prefs.edit { putBoolean("reminder_enabled", v) }

    /** Minutes after midnight. Default 9:00 PM. */
    var reminderMinuteOfDay: Int
        get() = prefs.getInt("reminder_minute", 21 * 60)
        set(v) = prefs.edit { putInt("reminder_minute", v) }

    companion object {
        private val ACCOUNT_KEYS = listOf(
            "last_email_scan", "gmail_needs_sign_in", "last_email_status", "last_email_check_at",
            "last_email_added", "last_email_scanned", "gmail_last_error", "gmail_last_error_at",
            "gmail_uid_validity", "gmail_uid_next", "gmail_all_mail",
        )

        /** How far back the first scan looks. */
        const val INITIAL_LOOKBACK_DAYS = 180L
    }
}
