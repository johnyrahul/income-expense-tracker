package dev.expensetracker.ui

import dev.expensetracker.data.Account
import dev.expensetracker.data.Ownership
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.parser.MonthOverview
import dev.expensetracker.parser.OverviewEntry
import java.time.YearMonth

/**
 * Builds a month's [Overview] from its transactions. Shared by the Overview screen and the
 * watch sync, so the watch shows exactly the phone's numbers.
 */
object OverviewBuilder {
    /**
     * [list] = transactions from 6 months before [m] to the end of [m] (the history the salary
     * hint and savings detection learn from). [accountId] = the Overview's account filter.
     */
    fun build(list: List<TxnWithAccount>, m: YearMonth, accountId: Long?, allAccounts: List<Account>): Overview {
        val zone = java.time.ZoneId.systemDefault()
        val savings = allAccounts.filter { it.isSavings && it.ownership != Ownership.NOT_MINE }
        val allOwn = list.filter { it.account?.ownership != Ownership.NOT_MINE }
        val own = allOwn.filter { accountId == null || it.txn.accountId == accountId }
        val allEntries = allOwn.associate { it.txn.id to entryOf(it, savings) }
        val entries = own.associate { it.txn.id to allEntries.getValue(it.txn.id) }
        fun monthOf(t: TxnWithAccount) = YearMonth.from(t.txn.timestamp.toLocalDate())
        val current = own.filter { monthOf(it) == m }
        val currentEntries = current.map { entries.getValue(it.txn.id) }
        val previousEntries = own.filter { monthOf(it) == m.minusMonths(1) }.map { entries.getValue(it.txn.id) }
        val history = entries.values.toList()
        // Payments into savings accounts (e.g. Sukanya) are investments even when the deposit
        // alert never came: learned from the months where both alerts did (from every account,
        // since the deposit lands in another account than the one the payment left).
        val savingsPayees = MonthOverview.savingsPayees(allEntries.values.toList(), zone)
        val buckets = MonthOverview.buckets(currentEntries, savingsPayees)
        val totals = MonthOverview.totals(currentEntries, buckets)
        val previousWindow = MonthOverview.comparisonWindow(previousEntries, m, java.time.LocalDate.now(zone), zone)
        val before = MonthOverview.totals(previousWindow, MonthOverview.buckets(previousWindow, savingsPayees))
        val salaryIds = MonthOverview.salaryIds(history, zone)
        val salaryPending = m == YearMonth.now() && salaryIds.isNotEmpty() && current.none { it.txn.id in salaryIds }
        val salaryDay = if (salaryPending) {
            MonthOverview.usualSalaryDay(history.filter { YearMonth.from(MonthOverview.dayOf(it, zone)) != m }, zone)
        } else {
            null
        }
        return Overview(
            month = m,
            totals = totals,
            // A month without its salary yet would show a meaningless drop in income.
            incomeChange = if (salaryPending) null else MonthOverview.percentChange(totals.incomePaise, before.incomePaise),
            spentChange = MonthOverview.percentChange(totals.spentPaise, before.spentPaise),
            investedChange = MonthOverview.percentChange(totals.investedPaise, before.investedPaise),
            leftOverChange = if (salaryPending) null else MonthOverview.percentChange(totals.leftOverPaise, before.leftOverPaise),
            salaryDueDay = salaryDay,
            buckets = buckets,
            transactions = current,
        )
    }

    fun entryOf(t: TxnWithAccount, savings: List<Account>) = OverviewEntry(
        id = t.txn.id,
        amountPaise = t.txn.amountPaise,
        isIncome = t.txn.isIncome,
        timestamp = t.txn.timestamp,
        category = t.txn.category,
        merchant = t.txn.merchant,
        intoSavings = t.account?.isSavings == true,
        userSet = t.txn.userSet,
        toSavings = !t.txn.isIncome && t.account?.isSavings != true &&
            savings.any { it.id != t.txn.accountId && MonthOverview.namesAccount(t.txn.rawText, it.last4) },
    )
}
