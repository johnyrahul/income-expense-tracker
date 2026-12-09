package dev.expensetracker.data

import android.util.Log

/**
 * The one-time clean-ups that run at app start after a parser fix, in one list. Each pass runs
 * once per bump of its version (stored in [Settings]); bump a version to run that pass again on
 * every phone. Every pass keeps what the user set (see Repairs.kt).
 */
class Maintenance(private val repository: TransactionRepository, private val settings: Settings) {

    suspend fun run() {
        // Gmail is the only source: SMS transactions become their email's, or go (once).
        if (!settings.smsDataRemoved) {
            val deleted = repository.removeSmsData()
            Log.i(TAG, "removed $deleted SMS-only transactions")
            settings.smsDataRemoved = true
        }
        if (settings.emailRepairVersion < EMAIL_REPAIR_VERSION) {
            repository.repairEmailTransactions()
            settings.emailRepairVersion = EMAIL_REPAIR_VERSION
        }
        if (settings.duplicateRepairVersion < DUPLICATE_REPAIR_VERSION) {
            val merged = repository.mergeDuplicateEmailTransactions()
            val orders = repository.mergeDuplicatePlatformOrders()
            val promoted = repository.promotePlatformEmails()
            Log.i(TAG, "merged $merged duplicate email transactions, $orders fund orders recorded twice, $promoted platform emails made the record")
            settings.duplicateRepairVersion = DUPLICATE_REPAIR_VERSION
        }
        if (settings.accountRepairVersion < ACCOUNT_REPAIR_VERSION) {
            val merged = repository.mergeSingleCardAccounts()
            Log.i(TAG, "merged $merged numbered entries of one-card products into their card")
            settings.accountRepairVersion = ACCOUNT_REPAIR_VERSION
        }
        if (settings.statementRepairVersion < STATEMENT_REPAIR_VERSION) {
            repository.repairStatements()
            settings.statementRepairVersion = STATEMENT_REPAIR_VERSION
        }
    }

    companion object {
        private const val TAG = "ExpenseTracker"
        /** Bump to re-run [repairEmailTransactions] once after parser fixes. */
        const val EMAIL_REPAIR_VERSION = 8
        /** Bump to merge Gmail transactions stored twice once more, after matching improves. */
        const val DUPLICATE_REPAIR_VERSION = 3
        /** Bump to merge numbered entries of one-card products (Scapia) into their card once more. */
        const val ACCOUNT_REPAIR_VERSION = 2
        /** Bump to re-read stored card statements once after statement parser fixes. */
        const val STATEMENT_REPAIR_VERSION = 4
    }
}
