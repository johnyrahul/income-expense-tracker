package dev.expensetracker.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import dev.expensetracker.ExpenseTrackerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Picks up new bank SMS as they arrive. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return
        // A long SMS arrives in parts; join them per sender.
        val bySender = messages.groupBy { it.displayOriginatingAddress }
        val app = context.applicationContext as ExpenseTrackerApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                for ((sender, parts) in bySender) {
                    val body = parts.joinToString("") { it.displayMessageBody.orEmpty() }
                    val date = parts.first().timestampMillis
                    app.smsImporter.ingest(sender, body, date)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
