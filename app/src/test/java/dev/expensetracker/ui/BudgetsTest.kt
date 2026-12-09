package dev.expensetracker.ui

import android.app.Application
import dev.expensetracker.data.Budget
import dev.expensetracker.data.Sources
import dev.expensetracker.data.Txn
import dev.expensetracker.data.TxnWithAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BudgetsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val dec = YearMonth.of(2026, 12)
    private var n = 0

    private fun spend(category: String, rupees: Long, month: YearMonth = dec, income: Boolean = false) = TxnWithAccount(
        Txn(
            amountPaise = rupees * 100, isIncome = income, timestamp = month.atDay(5).atStartOfDay(zone).toInstant().toEpochMilli(),
            merchant = "x", category = category, needsReview = false, accountId = null, mode = "UPI",
            source = Sources.MANUAL, sourceKey = "k${n++}",
        ),
        null,
    )

    @Test fun statusThresholds() {
        assertEquals(BudgetStatus.ON_TRACK, Budgets.status(7_999_00, 10_000_00))
        assertEquals(BudgetStatus.CLOSE, Budgets.status(8_000_00, 10_000_00))
        assertEquals(BudgetStatus.CLOSE, Budgets.status(10_000_00, 10_000_00))
        assertEquals(BudgetStatus.OVER, Budgets.status(10_000_01, 10_000_00))
    }

    @Test fun monthUsesThisMonthsLimitOverTheEveryMonthOne() {
        val budgets = listOf(Budget("", "Food", 8_000_00), Budget("2026-12", "Food", 9_000_00), Budget("", "Fuel", 5_000_00))
        val b = Budgets.month(dec, listOf(spend("Food", 9_840), spend("Fuel", 4_300), spend("Health", 2_100), spend("Salary", 50_000, income = true)), budgets)
        val food = b.lines.single { it.category == "Food" }
        assertEquals(9_000_00L, food.limitPaise)
        assertTrue(food.oneMonthOnly)
        assertEquals(BudgetStatus.OVER, food.status)
        assertEquals(BudgetStatus.CLOSE, b.lines.single { it.category == "Fuel" }.status)
        assertEquals(listOf("Health"), b.unbudgeted.map { it.category })
        assertEquals("over first", "Food", b.lines.first().category)
    }

    @Test fun evenPace() {
        assertEquals(9f / 31f, Budgets.pace(dec, LocalDate.of(2026, 12, 9)), 0.0001f)
        assertEquals(1f, Budgets.pace(YearMonth.of(2026, 11), LocalDate.of(2026, 12, 9)), 0f)
    }

    @Test fun historyTableAndOverspends() {
        val months = (5 downTo 0).map { dec.minusMonths(it.toLong()) }
        val list = listOf(spend("Food", 7_200, months[0]), spend("Food", 9_600, months[3]), spend("Food", 8_000, months[5]))
        val history = Budgets.months(months, list, listOf(Budget("", "Food", 8_000_00)), zone)
        val row = Budgets.historyRows(history).single()
        assertEquals(listOf(7_200_00L, 0L, 0L, 9_600_00L, 0L, 8_000_00L), row.cells.map { it.spentPaise })
        assertEquals(listOf(false, false, false, true, false, false), row.cells.map { it.isOver })
        val over = Budgets.overspends(history).single()
        assertEquals(months[3], over.month)
        assertEquals(1_600_00L, over.overPaise)
        // The 3 months before December: September to November.
        assertEquals(9_600_00L / 3, Budgets.averageBefore(history, dec, "Food"))
    }

    @Test fun alertsOncePerCategoryPerMonth() {
        val b = Budgets.month(dec, listOf(spend("Food", 9_000), spend("Fuel", 4_500)), listOf(Budget("", "Food", 8_000_00), Budget("", "Fuel", 5_000_00)))
        val first = Budgets.alertsToSend(b, emptySet()).map { it.first.category to it.second }.toSet()
        assertEquals(setOf("Food" to Budgets.Alert.OVER, "Fuel" to Budgets.Alert.CLOSE), first)
        val sent = setOf(Budgets.alertKey(dec, "Food", Budgets.Alert.OVER), Budgets.alertKey(dec, "Fuel", Budgets.Alert.CLOSE))
        assertTrue(Budgets.alertsToSend(b, sent).isEmpty())
    }
}
