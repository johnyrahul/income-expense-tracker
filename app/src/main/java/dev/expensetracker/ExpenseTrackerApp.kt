package dev.expensetracker

import android.app.Application
import dev.expensetracker.data.AppDatabase
import dev.expensetracker.data.Maintenance
import dev.expensetracker.data.Settings
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.reminder.BillReminder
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
        dev.expensetracker.ai.OnDeviceModel.settings = settings
        CashReminder.createChannel(this)
        CashReminder.schedule(this)
        SyncWorker.schedule(this)
        BillReminder.createChannel(this)
        BillReminder.schedule(this)
        dev.expensetracker.reminder.BudgetReminder.createChannel(this)
        // After parser fixes, re-read the Gmail alerts already imported once.
        appScope.launch { Maintenance(repository, settings).run() }
    }
}
