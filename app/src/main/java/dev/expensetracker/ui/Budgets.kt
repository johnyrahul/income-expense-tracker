package dev.expensetracker.ui

import dev.expensetracker.data.Budget
import dev.expensetracker.data.Ownership
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.parser.Categorizer
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** How a category is doing against its limit. */
enum class BudgetStatus(val label: String) { OVER("Over"), CLOSE("Close"), ON_TRACK("On track") }

/** One budget head for a month: its limit and what was spent. */
data class BudgetLine(val category: String, val limitPaise: Long?, val spentPaise: Long, val oneMonthOnly: Boolean) {
    val overPaise: Long get() = limitPaise?.let { spentPaise - it } ?: 0
    val isOver: Boolean get() = limitPaise != null && spentPaise > limitPaise
    val status: BudgetStatus get() = Budgets.status(spentPaise, limitPaise)
}

data class BudgetMonth(
    val month: YearMonth,
    /** Budgeted heads, most overspent first. */
    val lines: List<BudgetLine> = emptyList(),
    /** Spending in categories without a budget. */
    val unbudgeted: List<CategoryTotal> = emptyList(),
) {
    val limitPaise: Long get() = lines.sumOf { it.limitPaise ?: 0 }
    val spentInBudgetPaise: Long get() = lines.sumOf { it.spentPaise }
    val overCount: Int get() = lines.count { it.status == BudgetStatus.OVER }
    val closeCount: Int get() = lines.count { it.status == BudgetStatus.CLOSE }
    val onTrackCount: Int get() = lines.count { it.status == BudgetStatus.ON_TRACK }
    /** What was spent in [category] this month, budgeted or not. */
    fun spentIn(category: String): Long =
        lines.firstOrNull { it.category == category }?.spentPaise ?: unbudgeted.firstOrNull { it.category == category }?.totalPaise ?: 0
}

/** One cell of the last-6-months table: spent in a category in a month, against that month's limit. */
data class BudgetCell(val month: YearMonth, val spentPaise: Long, val limitPaise: Long?) {
    val isOver: Boolean get() = limitPaise != null && spentPaise > limitPaise
}

data class BudgetHistoryRow(val category: String, val cells: List<BudgetCell>)

/** A category and month that went over its limit, for "Where you overspent". */
data class Overspend(val category: String, val month: YearMonth, val overPaise: Long)

/** Budget sums and statuses. Pure, so the screen and the reminders agree. */
object Budgets {
    /** At this share of the limit a category is "Close". */
    const val CLOSE_AT = 0.8

    fun status(spentPaise: Long, limitPaise: Long?): BudgetStatus = when {
        limitPaise == null -> BudgetStatus.ON_TRACK
        spentPaise > limitPaise -> BudgetStatus.OVER
        spentPaise >= limitPaise * CLOSE_AT -> BudgetStatus.CLOSE
        else -> BudgetStatus.ON_TRACK
    }

    /** Spending per category (own accounts; no transfers, card bills or lending). */
    fun spendByCategory(list: List<TxnWithAccount>): Map<String, Long> =
        list.filter {
            !it.txn.isIncome && it.account?.ownership != Ownership.NOT_MINE &&
                it.txn.category !in Categorizer.NON_SPEND_CATEGORIES
        }.groupBy { it.txn.category }.mapValues { (_, items) -> items.sumOf { it.txn.amountPaise } }

    /** Limits that apply in [month]: every-month ones, overridden by ones set for that month (true). */
    fun limitsFor(budgets: List<Budget>, month: YearMonth): Map<String, Pair<Long, Boolean>> {
        val key = month.toString()
        val every = budgets.filter { it.month.isEmpty() }.associate { it.category to (it.amountPaise to false) }
        val only = budgets.filter { it.month == key }.associate { it.category to (it.amountPaise to true) }
        return every + only
    }

    fun month(month: YearMonth, list: List<TxnWithAccount>, budgets: List<Budget>): BudgetMonth {
        val spent = spendByCategory(list)
        val limits = limitsFor(budgets, month)
        val lines = limits.map { (c, l) -> BudgetLine(c, l.first, spent[c] ?: 0, l.second) }
            .sortedWith(compareBy<BudgetLine> { it.status.ordinal }.thenByDescending { it.overPaise })
        val unbudgeted = spent.filterKeys { it !in limits }.filterValues { it > 0 }
            .map { (c, v) -> CategoryTotal(c, v) }.sortedByDescending { it.totalPaise }
        return BudgetMonth(month, lines, unbudgeted)
    }

    /** Splits [list] by month and sums each of [months]. */
    fun months(months: List<YearMonth>, list: List<TxnWithAccount>, budgets: List<Budget>, zone: ZoneId = ZoneId.systemDefault()): List<BudgetMonth> {
        val byMonth = list.groupBy { YearMonth.from(Instant.ofEpochMilli(it.txn.timestamp).atZone(zone)) }
        return months.map { month(it, byMonth[it].orEmpty(), budgets) }
    }

    /** How far through [month] we are on [today]: the even-pace marker. 1 for a past month. */
    fun pace(month: YearMonth, today: LocalDate): Float = when {
        month < YearMonth.from(today) -> 1f
        month > YearMonth.from(today) -> 0f
        else -> today.dayOfMonth.toFloat() / month.lengthOfMonth()
    }

    /** Rows for the categories with a limit in any of [history]'s months, oldest month first. */
    fun historyRows(history: List<BudgetMonth>): List<BudgetHistoryRow> {
        val categories = history.flatMap { m -> m.lines.map { it.category } }.distinct()
        return categories.map { c ->
            BudgetHistoryRow(c, history.map { m -> BudgetCell(m.month, m.spentIn(c), m.lines.firstOrNull { it.category == c }?.limitPaise) })
        }.sortedBy { it.category }
    }

    /** Every month and category over its limit in [history], biggest first. */
    fun overspends(history: List<BudgetMonth>): List<Overspend> =
        history.flatMap { m -> m.lines.filter { it.isOver }.map { Overspend(it.category, m.month, it.overPaise) } }
            .sortedByDescending { it.overPaise }

    /** Average monthly spend in [category] over the [n] months before [month], from [history]. */
    fun averageBefore(history: List<BudgetMonth>, month: YearMonth, category: String, n: Int = 3): Long? {
        val months = history.filter { it.month < month && it.month >= month.minusMonths(n.toLong()) }
        if (months.isEmpty()) return null
        return months.sumOf { it.spentIn(category) } / months.size
    }

    enum class Alert { CLOSE, OVER }

    fun alertKey(month: YearMonth, category: String, alert: Alert) = "$month|$category|${alert.name}"

    /**
     * The alerts to send for [b] that haven't been sent ([sent] holds [alertKey]s): one when a
     * category reaches [CLOSE_AT] of its limit and one when it goes over, each once a month.
     * A category that goes straight over gets only the "over" one.
     */
    fun alertsToSend(b: BudgetMonth, sent: Set<String>): List<Pair<BudgetLine, Alert>> = b.lines.mapNotNull { line ->
        when (line.status) {
            BudgetStatus.OVER -> if (alertKey(b.month, line.category, Alert.OVER) !in sent) line to Alert.OVER else null
            BudgetStatus.CLOSE -> if (alertKey(b.month, line.category, Alert.CLOSE) !in sent) line to Alert.CLOSE else null
            BudgetStatus.ON_TRACK -> null
        }
    }
}
