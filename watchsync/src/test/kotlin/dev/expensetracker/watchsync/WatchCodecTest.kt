package dev.expensetracker.watchsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchCodecTest {
    private fun month(name: String, txns: Int) = WatchMonth(
        month = name,
        incomePaise = 12_000_000, spentPaise = 4_218_000, investedPaise = 1_652_000, leftOverPaise = 6_130_000,
        incomeChange = null, spentChange = 8, investedChange = -3, leftOverChange = null,
        compareLabel = "vs 1–12 Nov", salaryDueDay = 1, reviewCount = 3,
        cards = listOf(WatchLine("Axis credit card", 1_200_000)),
        banks = listOf(WatchLine("HDFC ••1234", 300_000)),
        other = listOf(WatchLine("Cash / manual", 5_000)),
        invested = listOf(WatchLine("Zerodha", 1_000_000)),
        topCategories = listOf(WatchLine("Food", 984_000), WatchLine("Shopping", 721_000)),
        txns = List(txns) { i ->
            WatchTxn(
                id = i.toLong(), timestamp = 1_765_000_000_000L + i, merchant = "Swiggy order $i", category = "Food",
                amountPaise = 48_600L + i, isIncome = i % 7 == 0, account = if (i % 3 == 0) null else "Axis credit card",
                bucket = if (i % 5 == 0) null else "SPENT", needsReview = i % 4 == 0,
            )
        },
    )

    @Test
    fun roundTrips() {
        val s = WatchSnapshot(1_765_555_555_555L, listOf(month("2026-12", 40), month("2026-11", 0)))
        assertEquals(s, WatchCodec.decode(WatchCodec.encode(s)))
    }

    @Test
    fun sixFullMonthsFitInOneMessage() {
        val s = WatchSnapshot(0, List(6) { month("2026-0${it + 1}", 200) })
        val size = WatchCodec.encode(s).size
        assertTrue("snapshot is $size bytes", size < WatchPaths.MAX_BYTES)
    }

    @Test
    fun rejectsGarbage() {
        assertNull(WatchCodec.decode(byteArrayOf(1, 2, 3)))
    }
}
