package dev.expensetracker

import android.app.Application
import android.util.Log
import dev.expensetracker.data.AppDatabase
import dev.expensetracker.data.Settings
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.sync.GmailImporter
import dev.expensetracker.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Manual dependency container: the app is small enough not to need a DI framework. */
class ExpenseTrackerApp : Application() {
    val database by lazy { AppDatabase.create(this) }
    val settings by lazy { Settings(this) }
    val repository by lazy { TransactionRepository(database) }
    val gmailImporter by lazy { GmailImporter(repository, settings) }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        CashReminder.createChannel(this)
        CashReminder.schedule(this)
        SyncWorker.schedule(this)
        // After parser fixes, re-read the Gmail alerts already imported once.
        appScope.launch {
            // Gmail is the only source: SMS transactions become their email's, or go (once).
            if (!settings.smsDataRemoved) {
                val deleted = repository.removeSmsData()
                Log.i("ExpenseTracker", "removed $deleted SMS-only transactions")
                settings.smsDataRemoved = true
            }
            if (settings.emailRepairVersion < EMAIL_REPAIR_VERSION) {
                repository.repairEmailTransactions()
                // Version 4: merge Gmail alerts that duplicate an SMS transaction (late emails,
                // cards without digits in the SMS).
                if (settings.emailRepairVersion < 4) {
                    val merged = repository.mergeEmailDuplicatesOfSms()
                    android.util.Log.i("ExpenseTracker", "merged $merged email duplicates of SMS transactions")
                }
                settings.emailRepairVersion = EMAIL_REPAIR_VERSION
            }
        }
    }

    companion object {
        /** Bump to re-run [TransactionRepository.repairEmailTransactions] once after parser fixes. */
        const val EMAIL_REPAIR_VERSION = 4
    }
}
