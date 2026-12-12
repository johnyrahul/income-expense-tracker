package dev.expensetracker.watch

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import dev.expensetracker.data.Ownership
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.ui.OverviewBuilder
import dev.expensetracker.ui.OverviewList
import dev.expensetracker.ui.compareLabel
import dev.expensetracker.ui.toLocalDate
import dev.expensetracker.watchsync.WatchCodec
import dev.expensetracker.watchsync.WatchLine
import dev.expensetracker.watchsync.WatchMonth
import dev.expensetracker.watchsync.WatchPaths
import dev.expensetracker.watchsync.WatchSnapshot
import dev.expensetracker.watchsync.WatchTxn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.time.YearMonth

/**
 * Sends the watch app a read-only copy of the Overview and Transactions.
 *
 * Only to a watch that is directly connected (Bluetooth or the same Wi-Fi): nodes reached
 * through Google's cloud relay are skipped, and no Data Layer data items are used (they can
 * sync through the cloud). With no watch nearby this does nothing; the watch asks again when
 * it is opened.
 */
object WatchSync {
    private const val TAG = "WatchSync"
    /** Months sent, newest first. Dropped one by one if the message would be too big. */
    private const val MONTHS = 6
    private const val MAX_TXNS_PER_MONTH = 250
    private val lock = Mutex()

    suspend fun push(context: Context, repo: TransactionRepository) = lock.withLock {
        runCatching {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await().filter { it.isNearby }
            if (nodes.isEmpty()) return@runCatching
            var snapshot = build(repo)
            var bytes = WatchCodec.encode(snapshot)
            while (bytes.size > WatchPaths.MAX_BYTES && snapshot.months.size > 1) {
                snapshot = snapshot.copy(months = snapshot.months.dropLast(1))
                bytes = WatchCodec.encode(snapshot)
            }
            val client = Wearable.getMessageClient(context)
            nodes.forEach { client.sendMessage(it.id, WatchPaths.SNAPSHOT, bytes).await() }
            Log.i(TAG, "Sent ${snapshot.months.size} months (${bytes.size} bytes) to ${nodes.size} watch(es)")
        }.onFailure {
            // No Wear OS app / Play services on this phone, or the watch went away mid-send.
            Log.w(TAG, "Watch sync skipped: $it")
        }
        Unit
    }

    suspend fun build(repo: TransactionRepository, now: YearMonth = YearMonth.now()): WatchSnapshot {
        val oldest = now.minusMonths((MONTHS - 1).toLong())
        // Each month's overview learns from the 6 months before it, as on the phone.
        val all = repo.months(oldest.minusMonths(6), now.plusMonths(1)).first()
        val accounts = repo.allAccounts.first()
        val months = (0 until MONTHS).map { now.minusMonths(it.toLong()) }.map { m ->
            val window = all.filter {
                val ym = YearMonth.from(it.txn.timestamp.toLocalDate())
                ym >= m.minusMonths(6) && ym <= m
            }
            val held = repo.heldIn(m).first().filter { it.account?.ownership != Ownership.NOT_MINE }
            monthOf(OverviewBuilder.build(window, m, null, accounts), held)
        }
        return WatchSnapshot(System.currentTimeMillis(), months)
    }

    private fun monthOf(o: dev.expensetracker.ui.Overview, held: List<TxnWithAccount>): WatchMonth {
        val t = o.totals
        val byAccount = o.spentByAccount
        val heldIds = held.map { it.txn.id }.toSet()
        val review = held + o.transactions.filter { it.txn.needsReview && it.txn.id !in heldIds }
        val categories = o.list(OverviewList.SPENT).filter { !it.txn.isIncome }
            .groupBy { it.txn.category }
            .map { (c, items) -> WatchLine(c, items.sumOf { it.txn.amountPaise }) }
            .sortedByDescending { it.paise }
            .take(5)
        val rows = (o.transactions.filter { it.txn.id !in heldIds } + held)
            .sortedByDescending { it.txn.timestamp }
            .take(MAX_TXNS_PER_MONTH)
            .map { w ->
                WatchTxn(
                    id = w.txn.id,
                    timestamp = w.txn.timestamp,
                    merchant = w.txn.merchant,
                    category = w.txn.category,
                    amountPaise = w.txn.amountPaise,
                    isIncome = w.txn.isIncome,
                    account = w.account?.name,
                    bucket = if (w.txn.id in heldIds) null else o.buckets[w.txn.id]?.name,
                    needsReview = w.txn.needsReview || w.txn.id in heldIds,
                )
            }
        return WatchMonth(
            month = o.month.toString(),
            incomePaise = t.incomePaise,
            spentPaise = t.spentPaise,
            investedPaise = t.investedPaise,
            leftOverPaise = t.leftOverPaise,
            incomeChange = o.incomeChange,
            spentChange = o.spentChange,
            investedChange = o.investedChange,
            leftOverChange = o.leftOverChange,
            compareLabel = compareLabel(o),
            salaryDueDay = o.salaryDueDay,
            reviewCount = review.size,
            cards = byAccount.cards.map { WatchLine(it.name, it.paise) },
            banks = byAccount.banks.map { WatchLine(it.name, it.paise) },
            other = byAccount.other.map { WatchLine(it.name, it.paise) },
            invested = o.investedByPlatform.map { WatchLine(it.name, it.paise) },
            topCategories = categories,
            txns = rows,
        )
    }
}
