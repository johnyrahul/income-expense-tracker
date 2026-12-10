package dev.expensetracker.ai

import dev.expensetracker.parser.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class MoneyQuestionTest {
    private val today = YearMonth.of(2026, 12)
    private val zone = ZoneId.of("Asia/Kolkata")
    private val categories = listOf("Food & Dining", "Shopping", "Fuel", "Salary", "Other")

    private fun at(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000

    private val rows = listOf(
        MoneyRow(1, 500_00, at(2026, 11, 3), "Food & Dining", "SWIGGY", Bucket.SPENT),
        MoneyRow(2, 300_00, at(2026, 11, 9), "Food & Dining", "Zomato", Bucket.SPENT),
        MoneyRow(3, 100_00, at(2026, 11, 10), "Food & Dining", "SWIGGY", Bucket.REFUND),
        MoneyRow(4, 2_000_00, at(2026, 11, 12), "Fuel", "Indian Oil", Bucket.SPENT),
        MoneyRow(5, 85_000_00, at(2026, 11, 1), "Salary", "ACME", Bucket.INCOME),
        MoneyRow(6, 700_00, at(2026, 12, 2), "Food & Dining", "Swiggy Instamart", Bucket.SPENT),
        MoneyRow(7, 5_000_00, at(2026, 11, 5), "Other", "Self", Bucket.MOVED),
    )

    @Test fun readsJsonFilter() {
        val q = MoneyQuestion.parse("""{"kind": "SPENT", "period": "LAST_MONTH", "category": "food & dining", "payee": "NONE", "answer": "TOTAL"}""", today, categories)!!
        assertEquals(MoneyKind.SPENT, q.kind)
        assertEquals(YearMonth.of(2026, 11), q.from)
        assertEquals(YearMonth.of(2026, 11), q.to)
        assertEquals("Food & Dining", q.category)
        assertNull(q.payee)
    }

    @Test fun readsLinesAndRanges() {
        val q = MoneyQuestion.parse("kind: spent\nperiod: 2026-08 to 2026-11\npayee: Swiggy\nanswer: AVERAGE", today, categories)!!
        assertEquals(YearMonth.of(2026, 8), q.from)
        assertEquals(YearMonth.of(2026, 11), q.to)
        assertEquals("Swiggy", q.payee)
        assertEquals(MoneyAnswer.AVERAGE, q.answer)
        assertEquals(4, q.months)
    }

    @Test fun notAMoneyQuestion() {
        assertNull(MoneyQuestion.parse("""{"kind": "NONE"}""", today, categories))
        assertNull(MoneyQuestion.parse("I can't help with that", today, categories))
    }

    @Test fun periods() {
        assertEquals(YearMonth.of(2026, 10) to today, MoneyQuestion.period("LAST_3_MONTHS", today))
        assertEquals(YearMonth.of(2026, 1) to today, MoneyQuestion.period("THIS_YEAR", today))
        assertEquals(today to today, MoneyQuestion.period("2027-05", today)) // never in the future... clamped
    }

    @Test fun totalsNetRefundsAndSkipTransfers() {
        val q = MoneyQuery(MoneyKind.SPENT, YearMonth.of(2026, 11), YearMonth.of(2026, 11), category = "Food & Dining")
        val r = MoneyQuestion.answer(q, rows, zone)
        assertEquals(700_00, r.totalPaise) // 500 + 300 − 100 refund
        assertEquals(3, r.count)
        assertTrue(r.sentence.contains("₹700"))
        val all = MoneyQuestion.answer(q.copy(category = null), rows, zone)
        assertEquals(2_700_00, all.totalPaise) // the self transfer isn't spending
    }

    @Test fun payeeAndTopLists() {
        val q = MoneyQuery(MoneyKind.SPENT, YearMonth.of(2026, 11), today, payee = "swiggy")
        assertEquals(listOf(6L, 3L, 1L), MoneyQuestion.answer(q, rows, zone).ids)
        val top = MoneyQuestion.answer(MoneyQuery(MoneyKind.SPENT, YearMonth.of(2026, 11), YearMonth.of(2026, 11), answer = MoneyAnswer.TOP_PAYEES), rows, zone)
        assertEquals("Indian Oil" to 2_000_00L, top.lines.first())
    }

    @Test fun averageAndIncome() {
        val avg = MoneyQuestion.answer(MoneyQuery(MoneyKind.SPENT, YearMonth.of(2026, 11), today, category = "Food & Dining", answer = MoneyAnswer.AVERAGE), rows, zone)
        assertTrue(avg.sentence, avg.sentence.contains("₹700 a month")) // (700 + 700) / 2
        val income = MoneyQuestion.answer(MoneyQuery(MoneyKind.INCOME, YearMonth.of(2026, 11), YearMonth.of(2026, 11)), rows, zone)
        assertEquals(85_000_00, income.totalPaise)
        assertTrue(income.sentence.contains("₹85,000"))
    }

    @Test fun modelWordingOnlyKeptWithTheSameNumbers() {
        val r = MoneyQuestion.answer(MoneyQuery(MoneyKind.SPENT, YearMonth.of(2026, 11), YearMonth.of(2026, 11)), rows, zone)
        assertEquals("You spent ₹2,700 last month.", MoneyQuestion.checkedSentence("You spent ₹2,700 last month.", r))
        assertEquals(r.sentence, MoneyQuestion.checkedSentence("You spent ₹3,000 last month.", r))
        assertEquals(r.sentence, MoneyQuestion.checkedSentence(null, r))
    }

    @Test fun indianGrouping() {
        assertEquals("₹1,23,456", MoneyQuestion.rupees(123_456_00))
        assertEquals("₹999", MoneyQuestion.rupees(999_00))
    }
}
