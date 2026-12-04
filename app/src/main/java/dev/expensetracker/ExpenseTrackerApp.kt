package dev.expensetracker

import android.app.Application
import dev.expensetracker.data.AppDatabase
import dev.expensetracker.data.Settings
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.sync.GmailImporter
import dev.expensetracker.sync.GoogleAuth
import dev.expensetracker.sync.SmsImporter
import dev.expensetracker.sync.SyncWorker

/** Manual dependency container: the app is small enough not to need a DI framework. */
class ExpenseTrackerApp : Application() {
    val database by lazy { AppDatabase.create(this) }
    val settings by lazy { Settings(this) }
    val repository by lazy { TransactionRepository(database) }
    val smsImporter by lazy { SmsImporter(this, repository, settings) }
    val googleAuth by lazy { GoogleAuth(this) }
    val gmailImporter by lazy { GmailImporter(repository, settings, googleAuth) }

    override fun onCreate() {
        super.onCreate()
        CashReminder.createChannel(this)
        CashReminder.schedule(this)
        SyncWorker.schedule(this)
    }
}
