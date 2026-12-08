package dev.expensetracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.expensetracker.data.Sources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug builds only. Imports one bank alert sent from adb, the way a Gmail alert is imported:
 *
 *   adb shell am broadcast -n dev.expensetracker/.DebugIngestReceiver \
 *     --es sender alerts@hdfcbank.net --es text "Rs.250.00 debited ..." [--es source SMS]
 *
 * `source` defaults to EMAIL; SMS imitates a transaction imported before SMS reading was removed.
 */
class DebugIngestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: return
        val sender = intent.getStringExtra("sender")
        val source = if (intent.getStringExtra("source") == Sources.SMS) Sources.SMS else Sources.EMAIL
        val app = context.applicationContext as ExpenseTrackerApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val key = "debug:$source:${sender.orEmpty()}:${text.hashCode()}"
                // A card statement email becomes a bill, as in a Gmail sync.
                if (source == Sources.EMAIL && app.repository.ingestStatement(text, sender, System.currentTimeMillis(), key)) {
                    Log.i("ExpenseTracker", "debug ingest ($source from $sender): statement")
                    return@launch
                }
                val added = app.repository.ingestMessage(text, sender, System.currentTimeMillis(), source, key)
                Log.i("ExpenseTracker", "debug ingest ($source from $sender): added=$added")
            } finally {
                pending.finish()
            }
        }
    }
}
