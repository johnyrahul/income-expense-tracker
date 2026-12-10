package dev.expensetracker.ai

import android.util.Log
import dev.expensetracker.data.AiCheck
import dev.expensetracker.data.AiVerdicts
import dev.expensetracker.data.Settings
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.data.Txn
import dev.expensetracker.ui.categoriesFor
import dev.expensetracker.ui.formatPaise

/**
 * Runs the on-device AI over new email transactions, and over one transaction when the user taps
 * "Ask AI". Only suggests: a likely offer is held out of the totals until the user decides, and a
 * category is only applied when the user accepts it. Runs only while the app is open (Android
 * doesn't let the model run in the background), a few transactions at a time, never over history.
 */
class SmartChecker(
    private val repo: TransactionRepository,
    private val settings: Settings,
    private val ask: suspend (String) -> String? = OnDeviceModel::ask,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Checks up to [limit] new email transactions. Returns how many were checked. */
    suspend fun checkNew(limit: Int = BATCH): Int {
        if (!settings.smartSuggestionsEnabled) return 0
        val dao = repo.aiChecks
        // Only transactions added after the feature first ran: no bulk pass over history.
        if (settings.aiFirstTxnId < 0) {
            settings.aiFirstTxnId = dao.maxTxnId()
            return 0
        }
        var checked = 0
        for (t in dao.unchecked(settings.aiFirstTxnId, limit)) {
            val real = AiPrompt.needsRealCheck(t)
            val category = AiPrompt.needsCategoryCheck(t)
            if (!real && !category) {
                // Nothing to ask: remember it was looked at so it isn't picked up again.
                dao.upsert(AiCheck(t.id, AiVerdicts.REAL, "", settled = true, checkedAt = now()))
                continue
            }
            val answer = answer(t) ?: break // the model can't run now; try again next time
            val held = real && answer.verdict == AiVerdicts.OFFER
            val suggested = if (category) answer.category else null
            dao.upsert(
                AiCheck(
                    txnId = t.id,
                    verdict = answer.verdict,
                    reason = answer.reason,
                    category = suggested,
                    held = held,
                    settled = !held && suggested == null,
                    checkedAt = now(),
                ),
            )
            checked++
        }
        if (checked > 0) Log.i(TAG, "checked $checked new transactions")
        return checked
    }

    /** "Ask AI" on one transaction, old or new. Never holds it back: the user picks from the result. */
    suspend fun askAbout(txnId: Long): AiCheck? {
        val t = repo.txns.get(txnId) ?: return null
        val answer = answer(t) ?: return null
        val check = AiCheck(
            txnId = t.id,
            verdict = answer.verdict,
            reason = answer.reason,
            category = answer.category.takeUnless { t.userSet && it == t.category },
            held = false,
            settled = false,
            checkedAt = now(),
        )
        repo.aiChecks.upsert(check)
        return check
    }

    private suspend fun answer(t: Txn): AiAnswer? {
        val categories = categoriesFor(t.isIncome)
        val text = ask(AiPrompt.prompt(t, categories, formatPaise(t.amountPaise))) ?: return null
        return AiPrompt.parse(text, categories, t.category)
    }

    companion object {
        private const val TAG = "ExpenseTracker.AI"
        /** At most this many per app open, to stay within the phone's AI battery quota. */
        const val BATCH = 15
    }
}
