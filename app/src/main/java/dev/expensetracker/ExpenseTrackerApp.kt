package dev.expensetracker

import android.app.Application
import dev.expensetracker.data.AppDatabase
import dev.expensetracker.data.Settings
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.sync.GmailImporter
import dev.expensetracker.sync.SyncWorker

/** Manual dependency container: the app is small enough not to need a DI framework. */
class ExpenseTrackerApp : Application() {
    val database by lazy { AppDatabase.create(this) }
    val settings by lazy { Settings(this) }
    val repository by lazy { TransactionRepository(database) }
    val gmailImporter by lazy { GmailImporter(repository, settings) }

    override fun onCreate() {
        super.onCreate()
        // SMS reading was removed; remember when, so the SMS vs Gmail compare screen can say so.
        // Transactions already imported from SMS are kept.
        if (settings.smsStoppedAt == 0L) settings.smsStoppedAt = System.currentTimeMillis()
        CashReminder.createChannel(this)
        CashReminder.schedule(this)
        SyncWorker.schedule(this)
    }
}
