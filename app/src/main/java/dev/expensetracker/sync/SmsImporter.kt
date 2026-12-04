package dev.expensetracker.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.parser.TransactionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Reads bank alerts from the SMS inbox on the device. Nothing leaves the phone. */
class SmsImporter(
    private val context: Context,
    private val repo: TransactionRepository,
    private val settings: Settings,
) {
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** Scans messages newer than the last scan (first run: last 6 months). Returns new transactions added. */
    suspend fun scanInbox(): Int = withContext(Dispatchers.IO) { scanInboxBlocking(fullHistory = false) }

    /** Advanced: reads every message in the inbox, however old. Already-imported ones are skipped. */
    suspend fun scanWholeInbox(): Int = withContext(Dispatchers.IO) { scanInboxBlocking(fullHistory = true) }

    private suspend fun scanInboxBlocking(fullHistory: Boolean): Int {
        if (!hasPermission()) return 0
        if (settings.smsRepairVersion < REPAIR_VERSION) {
            repo.repairSmsTransactions()
            settings.smsRepairVersion = REPAIR_VERSION
            // Re-read the whole lookback window: messages an older version skipped (wrongly
            // treated as duplicates or non-transactions) get another chance. Imports are keyed,
            // so messages already in the database aren't added twice.
            settings.lastSmsScan = 0
        }
        val previousScan = if (fullHistory) 0L else settings.lastSmsScan
        var scanned = 0
        val since = when {
            fullHistory -> 0L
            previousScan > 0 -> previousScan - TimeUnit.DAYS.toMillis(1)
            else -> System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS)
        }
        val startedAt = System.currentTimeMillis()
        var added = 0
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(since.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            while (c.moveToNext()) {
                val address = c.getString(addrIdx)
                val body = c.getString(bodyIdx) ?: continue
                val date = c.getLong(dateIdx)
                // Rescans overlap the previous one by a day; count each message once.
                if (date >= previousScan) scanned++
                if (ingest(address, body, date)) added++
            }
        }
        settings.smsScannedCount = (if (previousScan == 0L) 0 else settings.smsScannedCount) + scanned
        settings.lastSmsScan = startedAt
        return added
    }

    suspend fun ingest(address: String?, body: String, date: Long): Boolean {
        if (!TransactionParser.isLikelyBankSender(address)) return false
        if (repo.messageAlreadyImported(legacySmsKey(address, body))) return false
        return repo.ingestMessage(body, address, date, Sources.SMS, smsKey(address, body))
    }

    companion object {
        /** Bump to re-run [TransactionRepository.repairSmsTransactions] once after parser fixes. */
        const val REPAIR_VERSION = 4

        // Bank alerts carry a date/ref, so sender + text identifies one message. The receiver and the
        // inbox report slightly different timestamps for the same SMS, so time is left out of the key.
        // Hashes letters and digits only: the same alert can differ in invisible spacing
        // depending on how it was read (live vs from the inbox).
        fun smsKey(address: String?, body: String): String {
            val text = TransactionRepository.normalizeText(body)
            return "sms:${address.orEmpty().uppercase()}:${text.length}:n${text.hashCode()}"
        }

        /** Key format used before v3, still checked so old messages aren't imported again. */
        fun legacySmsKey(address: String?, body: String): String {
            val text = body.replace(Regex("\\s+"), " ").trim()
            return "sms:${address.orEmpty().uppercase()}:${text.length}:${text.hashCode()}"
        }
    }
}
