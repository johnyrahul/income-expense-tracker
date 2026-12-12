package dev.expensetracker.watchsync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * What the phone sends the watch: a read-only copy of the Overview and Transactions for the
 * last few months. Built on the phone (so the numbers match it exactly) and sent straight to a
 * nearby watch over the Wearable Data Layer; it never goes through any server.
 */
data class WatchSnapshot(
    /** When the phone built it (epoch millis). */
    val builtAt: Long,
    /** Newest month first. */
    val months: List<WatchMonth>,
)

data class WatchMonth(
    /** "2026-12". */
    val month: String,
    val incomePaise: Long,
    val spentPaise: Long,
    val investedPaise: Long,
    val leftOverPaise: Long,
    val incomeChange: Int?,
    val spentChange: Int?,
    val investedChange: Int?,
    val leftOverChange: Int?,
    /** "vs Nov" or "vs 1–12 Nov". */
    val compareLabel: String,
    /** Set while this month's salary hasn't arrived: the day it usually does. */
    val salaryDueDay: Int?,
    val reviewCount: Int,
    val cards: List<WatchLine>,
    val banks: List<WatchLine>,
    /** Cash, manual entries without an account, FASTag/wallet. */
    val other: List<WatchLine>,
    val invested: List<WatchLine>,
    val topCategories: List<WatchLine>,
    /** Newest first. */
    val txns: List<WatchTxn>,
)

data class WatchLine(val name: String, val paise: Long)

data class WatchTxn(
    val id: Long,
    val timestamp: Long,
    val merchant: String,
    val category: String,
    val amountPaise: Long,
    val isIncome: Boolean,
    /** The card or account it came from, or null for cash / manual. */
    val account: String?,
    /** INCOME, SPENT, REFUND, INVESTED, MOVED, CARD_BILL; null when held out of the totals. */
    val bucket: String?,
    val needsReview: Boolean,
)

/** A compact, versioned binary form (gzip), small enough for one Data Layer message. */
object WatchCodec {
    const val VERSION = 1

    fun encode(s: WatchSnapshot): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { o ->
            o.writeInt(VERSION)
            o.writeLong(s.builtAt)
            o.writeInt(s.months.size)
            s.months.forEach { m ->
                o.writeUTF(m.month)
                o.writeLong(m.incomePaise); o.writeLong(m.spentPaise); o.writeLong(m.investedPaise); o.writeLong(m.leftOverPaise)
                o.writeNullableInt(m.incomeChange); o.writeNullableInt(m.spentChange)
                o.writeNullableInt(m.investedChange); o.writeNullableInt(m.leftOverChange)
                o.writeUTF(m.compareLabel)
                o.writeNullableInt(m.salaryDueDay)
                o.writeInt(m.reviewCount)
                listOf(m.cards, m.banks, m.other, m.invested, m.topCategories).forEach { lines ->
                    o.writeInt(lines.size)
                    lines.forEach { o.writeUTF(it.name.take(MAX_TEXT)); o.writeLong(it.paise) }
                }
                o.writeInt(m.txns.size)
                m.txns.forEach { t ->
                    o.writeLong(t.id); o.writeLong(t.timestamp)
                    o.writeUTF(t.merchant.take(MAX_TEXT)); o.writeUTF(t.category.take(MAX_TEXT))
                    o.writeLong(t.amountPaise); o.writeBoolean(t.isIncome)
                    o.writeNullableUtf(t.account?.take(MAX_TEXT)); o.writeNullableUtf(t.bucket)
                    o.writeBoolean(t.needsReview)
                }
            }
        }
        return bytes.toByteArray()
    }

    /** Null for a snapshot from a newer or older format, or a damaged one. */
    fun decode(data: ByteArray): WatchSnapshot? = runCatching {
        DataInputStream(GZIPInputStream(ByteArrayInputStream(data))).use { i ->
            if (i.readInt() != VERSION) return null
            val builtAt = i.readLong()
            val months = List(i.readInt()) {
                val month = i.readUTF()
                val income = i.readLong(); val spent = i.readLong(); val invested = i.readLong(); val left = i.readLong()
                val ic = i.readNullableInt(); val sc = i.readNullableInt(); val vc = i.readNullableInt(); val lc = i.readNullableInt()
                val compare = i.readUTF()
                val salaryDay = i.readNullableInt()
                val review = i.readInt()
                val groups = List(5) { List(i.readInt()) { WatchLine(i.readUTF(), i.readLong()) } }
                val txns = List(i.readInt()) {
                    WatchTxn(
                        id = i.readLong(), timestamp = i.readLong(),
                        merchant = i.readUTF(), category = i.readUTF(),
                        amountPaise = i.readLong(), isIncome = i.readBoolean(),
                        account = i.readNullableUtf(), bucket = i.readNullableUtf(),
                        needsReview = i.readBoolean(),
                    )
                }
                WatchMonth(
                    month, income, spent, invested, left, ic, sc, vc, lc, compare, salaryDay, review,
                    groups[0], groups[1], groups[2], groups[3], groups[4], txns,
                )
            }
            WatchSnapshot(builtAt, months)
        }
    }.getOrNull()

    private const val MAX_TEXT = 80

    private fun DataOutputStream.writeNullableInt(v: Int?) { writeBoolean(v != null); if (v != null) writeInt(v) }
    private fun DataInputStream.readNullableInt(): Int? = if (readBoolean()) readInt() else null
    private fun DataOutputStream.writeNullableUtf(v: String?) { writeBoolean(v != null); if (v != null) writeUTF(v) }
    private fun DataInputStream.readNullableUtf(): String? = if (readBoolean()) readUTF() else null
}

/** Data Layer message paths shared by the phone and the watch. */
object WatchPaths {
    /** Phone → watch: a [WatchCodec]-encoded snapshot. */
    const val SNAPSHOT = "/expense-tracker/snapshot"
    /** Watch → phone: "please send a fresh snapshot". */
    const val REQUEST = "/expense-tracker/request"
    /** "Open on phone" from the watch opens this link in the phone app; append the transaction id. */
    const val OPEN_TXN_URI = "expensetracker://txn/"

    /** Data Layer messages are limited to about 100 KB; stay well under it. */
    const val MAX_BYTES = 90_000
}
