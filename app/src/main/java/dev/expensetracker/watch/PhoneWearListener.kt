package dev.expensetracker.watch

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.watchsync.WatchPaths
import kotlinx.coroutines.runBlocking

/** Sends the watch app a fresh snapshot when it asks (it does so each time it is opened). */
class PhoneWearListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchPaths.REQUEST) return
        val app = application as ExpenseTrackerApp
        // Runs on the listener's own background thread; the service lives until this returns.
        runBlocking { WatchSync.push(this@PhoneWearListener, app.repository) }
    }
}
