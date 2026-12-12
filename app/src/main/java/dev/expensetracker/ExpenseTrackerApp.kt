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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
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
        keepWatchUpdated()
    }

    /**
     * Sends the watch app a fresh copy a few seconds after the data changes (a Gmail sync, an
     * edit), if a watch is nearby. Room re-emits on every change; the debounce batches a sync's
     * many inserts into one send.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun keepWatchUpdated() {
        val now = java.time.YearMonth.now()
        appScope.launch {
            kotlinx.coroutines.flow.combine(
                repository.months(now.minusMonths(5), now.plusMonths(1)),
                repository.allAccounts,
                repository.openAiChecks,
            ) { _, _, _ -> Unit }
                .debounce(5_000)
                .catch { android.util.Log.w("WatchSync", "Stopped watching for changes: $it") }
                .collect { dev.expensetracker.watch.WatchSync.push(this@ExpenseTrackerApp, repository) }
        }
    }
}
