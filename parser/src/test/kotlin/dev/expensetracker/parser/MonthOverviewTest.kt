package dev.expensetracker.parser

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse

class MonthOverviewTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private var nextId = 1L

    private fun at(date: String) = LocalDate.parse(date).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun e(
        rupees: Long,
        income: Boolean,
        date: String,
        category: String,
        merchant: String = "",
        savings: Boolean = false,
        userSet: Boolean = false,
    ) = OverviewEntry(nextId++, rupees * 100, income, at(date), category, merchant, savings, userSet)

    @Test
    fun investmentsAreNotSpendingAndRefundsReduceSpending() {
        val list = listOf(
            e(100_000, true, "2026-11-30", "Salary", "ACME LTD"),
            e(5_000, false, "2026-11-05", "Investments", "BSE"),
            e(2_000, false, "2026-11-06", "Shopping", "Amazon"),
            e(500, true, "2026-11-07", "Refund", "Amazon"),
            e(10_000, false, "2026-11-08", Categorizer.CARD_BILL),
            e(10_000, true, "2026-11-08", Categorizer.CARD_BILL),
        )
        val t = MonthOverview.totals(list)
        assertEquals(100_000_00L, t.incomePaise)
        assertEquals(1_500_00L, t.spentPaise)
        assertEquals(5_000_00L, t.investedPaise)
        assertEquals(0, t.movedCount)
        assertEquals(10_000_00L, t.cardBillPaise)
        assertEquals(1, t.cardBillCount)
        assertEquals((100_000 - 1_500 - 5_000) * 100L, t.leftOverPaise)
    }

    @Test
    fun depositIntoSavingsAccountIsInvestedNotIncome() {
        val debit = e(12_500, false, "2026-11-10", Categorizer.SELF_TRANSFER)
        val credit = e(12_500, true, "2026-11-10", Categorizer.SELF_TRANSFER, savings = true)
        val interest = e(800, true, "2026-11-30", "Interest", savings = true)
        val t = MonthOverview.totals(listOf(debit, credit, interest))
        assertEquals(12_500_00L, t.investedPaise)
        // Interest earned is income; the deposit itself isn't.
        assertEquals(800_00L, t.incomePaise)
        assertEquals(0L, t.spentPaise)
        assertEquals(1, t.movedCount)
    }

    @Test
    fun onlySalaryDividendsAndInterestAreIncome() {
        val list = listOf(
            e(50_000, true, "2026-11-01", "Salary"),
            e(1_200, true, "2026-11-05", MonthOverview.DIVIDEND),
            e(3_000, true, "2026-11-06", Categorizer.TRANSFERS),
            e(500, true, "2026-11-07", "Interest"),
            e(250, true, "2026-11-08", "Refund"),
            e(1_000, false, "2026-11-09", "Shopping"),
        )
        val t = MonthOverview.totals(list)
        assertEquals(51_700_00L, t.incomePaise)
        assertEquals(750_00L, t.spentPaise)
        assertEquals(1, t.movedCount)
    }

    @Test
    fun savingsDepositPaidByAnInvestmentsDebitIsNotCountedTwice() {
        val debit = e(12_500, false, "2026-11-10", "Investments")
        val credit = e(12_500, true, "2026-11-11", Categorizer.SELF_TRANSFER, savings = true)
        val t = MonthOverview.totals(listOf(debit, credit))
        assertEquals(12_500_00L, t.investedPaise)
    }

    @Test
    fun refundsNeverMakeSpendingNegative() {
        val t = MonthOverview.totals(listOf(e(900, true, "2026-11-07", "Refund")))
        assertEquals(0L, t.spentPaise)
        assertEquals(0L, t.incomePaise)
    }

    @Test
    fun currentMonthComparesWithSameDaysLastMonth() {
        val prev = listOf(e(100, false, "2026-11-03", "Fuel"), e(100, false, "2026-11-05", "Fuel"), e(100, false, "2026-11-20", "Fuel"))
        val window = MonthOverview.comparisonWindow(prev, YearMonth.of(2026, 12), LocalDate.of(2026, 12, 5), zone)
        assertEquals(2, window.size)
        val past = MonthOverview.comparisonWindow(prev, YearMonth.of(2026, 11), LocalDate.of(2026, 12, 5), zone)
        assertEquals(3, past.size)
    }

    @Test
    fun percentChange() {
        assertEquals(50, MonthOverview.percentChange(150, 100))
        assertEquals(-25, MonthOverview.percentChange(75, 100))
        assertEquals(200, MonthOverview.percentChange(100, -100))
        assertNull(MonthOverview.percentChange(100, 0))
    }

    @Test
    fun usualSalaryDayFromLabelledSalary() {
        val history = listOf(
            e(100_000, true, "2026-08-29", "Salary", "ACME"),
            e(100_000, true, "2026-09-30", "Salary", "ACME"),
            e(100_000, true, "2026-10-31", "Salary", "ACME"),
            e(100_000, true, "2026-11-28", "Salary", "ACME"),
        )
        assertEquals(30, MonthOverview.usualSalaryDay(history, zone))
    }

    @Test
    fun unlabelledRecurringBigCreditIsTreatedAsSalary() {
        val history = listOf(
            e(80_000, true, "2026-09-01", "Other", "NEFT ACME PVT"),
            e(80_000, true, "2026-10-01", "Other", "NEFT ACME PVT"),
            e(80_000, true, "2026-11-02", "Other", "NEFT ACME PVT"),
            e(20_000, true, "2026-11-15", "Other", "FRIEND"),
        )
        assertEquals(3, MonthOverview.salaryIds(history, zone).size)
        assertEquals(1, MonthOverview.usualSalaryDay(history, zone))
    }

    @Test
    fun noSalaryHintWithoutHistory() {
        assertNull(MonthOverview.usualSalaryDay(listOf(e(100_000, true, "2026-11-30", "Salary")), zone))
    }

    @Test
    fun ordinals() {
        assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "30th", "31st"),
            listOf(1, 2, 3, 4, 11, 12, 13, 21, 22, 30, 31).map(MonthOverview::ordinal))
    }

    @Test
    fun cardBillsAreTheirOwnTotal() {
        val list = listOf(
            // Two bills paid from the bank; only one card sent "payment received".
            e(74_765, false, "2026-12-04", Categorizer.CARD_BILL, "CRED Club"),
            e(34_200, false, "2026-12-04", Categorizer.CARD_BILL, "CRED Club"),
            e(34_200, true, "2026-12-04", Categorizer.CARD_BILL),
            e(3_000, false, "2026-12-03", Categorizer.SELF_TRANSFER),
        )
        val b = MonthOverview.buckets(list)
        assertEquals(3, b.values.count { it == Bucket.CARD_BILL })
        val t = MonthOverview.totals(list, b)
        assertEquals(108_965_00L, t.cardBillPaise)
        assertEquals(2, t.cardBillCount)
        assertEquals(1, t.movedCount)
        assertEquals(0L, t.spentPaise)
    }

    @Test
    fun paymentIntoASavingsAccountIsNotSpending() {
        // Any amount, marked only as a transfer or unknown, from any account.
        val debit = e(9_000, false, "2026-11-05", Categorizer.OTHER)
        val credit = e(9_000, true, "2026-11-05", Categorizer.SELF_TRANSFER, savings = true)
        val shop = e(9_000, false, "2026-11-06", "Shopping")
        val t = MonthOverview.totals(listOf(debit, credit, shop))
        assertEquals(9_000_00L, t.investedPaise)
        assertEquals(9_000_00L, t.spentPaise)
        assertEquals(1, t.movedCount)
    }

    @Test
    fun aCreditTheUserTaggedAsIncomeCounts() {
        val business = e(33_954, true, "2026-12-09", "Business", "PRADHAN", userSet = true)
        val other = e(1_000, true, "2026-12-09", Categorizer.OTHER, userSet = true)
        // Guessed categories other than salary, dividends and interest still don't count.
        val guessed = e(5_000, true, "2026-12-09", "Business")
        // The user saying it's a transfer, a refund or an investment sold isn't income.
        val transfer = e(2_000, true, "2026-12-09", Categorizer.TRANSFERS, userSet = true)
        val self = e(30_000, true, "2026-12-09", Categorizer.SELF_TRANSFER, userSet = true)
        val refund = e(300, true, "2026-12-09", "Refund", userSet = true)
        val sold = e(7_000, true, "2026-12-09", "Investments", userSet = true)
        val list = listOf(business, other, guessed, transfer, self, refund, sold)
        val b = MonthOverview.buckets(list)
        assertEquals(Bucket.INCOME, b[business.id])
        assertEquals(Bucket.INCOME, b[other.id])
        assertEquals(Bucket.MOVED, b[guessed.id])
        assertEquals(Bucket.MOVED, b[transfer.id])
        assertEquals(Bucket.MOVED, b[self.id])
        assertEquals(Bucket.REFUND, b[refund.id])
        assertEquals(Bucket.MOVED, b[sold.id])
        assertEquals(34_954_00L, MonthOverview.totals(list).incomePaise)
    }

    @Test
    fun aPaymentToASavingsAccountsHolderIsInvestedWhenTheDepositAlertIsMissing() {
        // Jun and Jul: SBI sent both alerts, so the payee is learned.
        val history = listOf(
            e(12_500, false, "2026-06-10", Categorizer.TRANSFERS, "NORARAHUL"),
            e(12_500, true, "2026-06-10", Categorizer.SELF_TRANSFER, savings = true),
            e(12_500, false, "2026-07-05", Categorizer.SELF_TRANSFER, "Ms. NORARAHUL"),
            e(12_500, true, "2026-07-05", Categorizer.SELF_TRANSFER, savings = true),
        )
        val payees = MonthOverview.savingsPayees(history, zone)
        assertEquals(setOf("norarahul"), payees)
        // October: only the payment's alert came. Any amount.
        val october = e(10_000, false, "2026-10-12", Categorizer.TRANSFERS, "NORARAHUL")
        // The user said it's spending: never moved.
        val gift = e(2_000, false, "2026-10-13", "Shopping", "NORARAHUL", userSet = true)
        val b = MonthOverview.buckets(listOf(october, gift), payees)
        assertEquals(Bucket.INVESTED, b[october.id])
        assertEquals(Bucket.SPENT, b[gift.id])
        assertEquals(10_000_00L, MonthOverview.totals(listOf(october, gift), b).investedPaise)
    }

    @Test
    fun oneSameAmountCoincidenceIsNotLearned() {
        val history = listOf(
            e(12_500, false, "2026-06-10", Categorizer.TRANSFERS, "LANDLORD"),
            e(12_500, true, "2026-06-11", Categorizer.SELF_TRANSFER, savings = true),
        )
        assertEquals(emptySet<String>(), MonthOverview.savingsPayees(history, zone))
    }

    @Test
    fun aPaymentNamingASavingsAccountsNumberIsInvested() {
        val si = OverviewEntry(nextId++, 12_500_00, false, at("2026-10-05"), Categorizer.TRANSFERS, "NORA R", toSavings = true)
        assertEquals(Bucket.INVESTED, MonthOverview.buckets(listOf(si))[si.id])
        // With the deposit alert too, the money is counted once.
        val deposit = e(12_500, true, "2026-10-05", Categorizer.SELF_TRANSFER, savings = true)
        assertEquals(12_500_00L, MonthOverview.totals(listOf(si, deposit)).investedPaise)
    }

    @Test
    fun alertsNameTheAccountTheMoneyWentTo() {
        assertTrue(MonthOverview.namesAccount("SBI Ac X9885 debited for SI Fund Transfer of Rs.12,500.00 to NORA R Ac X0398 on 05.09.26", "0398"))
        assertTrue(MonthOverview.namesAccount("| Beneficiary Account Number | x9200 |", "9200"))
        assertTrue(MonthOverview.namesAccount("Your A/C XXXXX670398 Credited", "0398"))
        assertFalse(MonthOverview.namesAccount("Your A/C XXXXX369885 Debited INR 12,500.00 -Transferred to Ms. NORARAHUL", "0398"))
        assertFalse(MonthOverview.namesAccount("Rs.10398 paid", "0398"))
        assertFalse(MonthOverview.namesAccount("Ac X03981", "0398"))
        assertFalse(MonthOverview.namesAccount("Ac X98", "98"))
    }
}
