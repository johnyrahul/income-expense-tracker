package dev.expensetracker.parser

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The facts about one transaction that the landing-screen overview needs. */
data class OverviewEntry(
    val id: Long,
    val amountPaise: Long,
    val isIncome: Boolean,
    val timestamp: Long,
    val category: String,
    val merchant: String = "",
    /** The money landed in an account the user marked as savings (e.g. Sukanya, PPF). */
    val intoSavings: Boolean = false,
    /** The user chose this transaction's category themselves. */
    val userSet: Boolean = false,
    /** A payment out whose alert names a savings account's number (e.g. "to NORA R Ac X0398"). */
    val toSavings: Boolean = false,
)

/** Which overview card a transaction counts towards. */
enum class Bucket {
    INCOME,
    SPENT,
    /** Refunds and cashback: shown under Spent, and they reduce it. */
    REFUND,
    INVESTED,
    /** Self transfers and lending, and money received that isn't salary or a dividend. */
    MOVED,
    /** Credit card bill payments, shown on their own: the card spends were already counted. */
    CARD_BILL,
}

data class OverviewTotals(
    val incomePaise: Long = 0,
    /** Spending net of refunds, never below zero. */
    val spentPaise: Long = 0,
    val investedPaise: Long = 0,
    val movedCount: Int = 0,
    /** Card bills paid: the payments out of bank accounts, or the cards' "payment received" when larger. */
    val cardBillPaise: Long = 0,
    val cardBillCount: Int = 0,
) {
    val leftOverPaise: Long get() = incomePaise - spentPaise - investedPaise
}

object MonthOverview {
    const val INVESTMENTS = "Investments"
    const val REFUND = "Refund"
    const val SALARY = "Salary"
    const val DIVIDEND = "Dividend"
    const val INTEREST = "Interest"
    /**
     * Only these credits are income; other money in (transfers, sales, refunds…) isn't counted.
     * Interest (bond payouts, savings interest) counts as income (asked for 2026-12-08).
     */
    val INCOME = setOf(SALARY, DIVIDEND, INTEREST)

    /**
     * Credits that are never income, even when the user chose the category: money moving
     * (transfers, investments sold or redeemed) and refunds.
     */
    private val NEVER_INCOME = setOf(Categorizer.TRANSFERS, INVESTMENTS, REFUND)

    /**
     * True when a credit counts as income: salary, dividends and interest always, and any other
     * category the user picked for it themselves (e.g. Business), since tagging it as income is
     * their call. Guessed categories other than those three don't count.
     */
    fun countsAsIncome(isIncome: Boolean, category: String, userSet: Boolean): Boolean =
        isIncome && category !in Categorizer.NON_SPEND_CATEGORIES && category != Categorizer.CARD_BILL &&
            (category in INCOME || (userSet && category !in NEVER_INCOME))

    /** Credits into a savings account that are the user's own money going in, not earnings. */
    private val SAVINGS_DEPOSIT_CATEGORIES = setOf(
        Categorizer.SELF_TRANSFER, Categorizer.TRANSFERS, Categorizer.OTHER, INVESTMENTS,
    )
    private const val DAY = 24 * 60 * 60 * 1000L

    /**
     * Puts each entry in its bucket. A deposit into a savings account counts as invested, unless
     * the debit that paid for it is already counted as an Investments spend (same amount within
     * 3 days), so the same money isn't counted twice.
     */
    fun buckets(entries: List<OverviewEntry>, savingsPayees: Set<String> = emptySet()): Map<Long, Bucket> {
        val investmentDebits = entries.filter { !it.isIncome && it.category == INVESTMENTS }
        // The payment out that funded a savings deposit (same amount, within 3 days), when it's
        // only marked as a transfer or unknown: the user's own money moving, not spending. Any
        // amount, from any account; each deposit pairs with one payment.
        val savingsDeposits = entries.filter { it.isIncome && it.intoSavings && it.category in SAVINGS_DEPOSIT_CATEGORIES }
        val funding = HashSet<Long>()
        for (d in savingsDeposits) {
            entries.filter {
                !it.isIncome && it.category in FUNDING_CATEGORIES && it.id !in funding &&
                    it.amountPaise == d.amountPaise && kotlin.math.abs(it.timestamp - d.timestamp) <= 3 * DAY
            }.minByOrNull { kotlin.math.abs(it.timestamp - d.timestamp) }?.let { funding += it.id }
        }
        return entries.associate { e ->
            e.id to when {
                e.id in funding -> Bucket.MOVED
                // A payment into a savings account whose deposit alert never came (banks don't
                // always send one): the payment itself is the investment.
                paysIntoSavings(e, savingsPayees) -> Bucket.INVESTED
                else -> bucketOf(e, investmentDebits)
            }
        }
    }

    private fun paysIntoSavings(e: OverviewEntry, savingsPayees: Set<String>): Boolean =
        !e.isIncome && e.category in FUNDING_CATEGORIES &&
            (e.toSavings || payeeKey(e.merchant).let { it.isNotEmpty() && it in savingsPayees })

    /**
     * Payees the user pays into savings accounts (e.g. "NORARAHUL", the name an SBI debit alert
     * gives for a daughter's Sukanya account), learned from [history]: payments out that funded
     * a savings deposit (same amount, within 3 days) in at least 2 different months, so one
     * same-amount coincidence isn't learned. Payments that name a savings account's number count too.
     */
    fun savingsPayees(history: List<OverviewEntry>, zone: ZoneId): Set<String> {
        val deposits = history.filter { it.isIncome && it.intoSavings && it.category in SAVINGS_DEPOSIT_CATEGORIES }
        val paid = ArrayList<OverviewEntry>()
        val used = HashSet<Long>()
        for (d in deposits) {
            history.filter {
                !it.isIncome && it.id !in used && it.category in LEARN_CATEGORIES && payeeKey(it.merchant).isNotEmpty() &&
                    it.amountPaise == d.amountPaise && kotlin.math.abs(it.timestamp - d.timestamp) <= 3 * DAY
            }.minByOrNull { kotlin.math.abs(it.timestamp - d.timestamp) }?.let { used += it.id; paid += it }
        }
        paid += history.filter { !it.isIncome && it.toSavings && it.id !in used && payeeKey(it.merchant).isNotEmpty() }
        return paid.groupBy { payeeKey(it.merchant) }
            .filterValues { list -> list.map { YearMonth.from(dayOf(it, zone)) }.toSet().size >= 2 }
            .keys
    }

    /**
     * True when a payment alert names the account ending [last] as where the money went, masked
     * the way banks write it: "to NORA R Ac X0398", "Beneficiary Account Number | x9200",
     * "A/c XXXXX670398". Needs at least 3 digits, so a short number can't match by chance.
     */
    fun namesAccount(text: String, last: String): Boolean {
        if (last.length < 3 || !last.all { it.isDigit() }) return false
        return Regex("(?i)(?:\\bx+|\\*+)\\d*" + last + "(?!\\d)").containsMatchIn(text)
    }

    /** What a payment into a savings account may be marked as when learning its payee. */
    private val LEARN_CATEGORIES = setOf(Categorizer.TRANSFERS, Categorizer.OTHER, Categorizer.SELF_TRANSFER, INVESTMENTS)

    /** "Ms. NORARAHUL" and "NORA RAHUL" are one payee: letters and digits only, without a title. */
    fun payeeKey(merchant: String): String =
        merchant.lowercase().replace(TITLE, "").filter { it.isLetterOrDigit() }

    private val TITLE = Regex("^\\s*(mr|mrs|ms|miss|master|dr|shri|smt)\\.?\\s+")

    /** What the payment into a savings account may be marked as before the user says. */
    private val FUNDING_CATEGORIES = setOf(Categorizer.TRANSFERS, Categorizer.OTHER)

    private fun bucketOf(e: OverviewEntry, investmentDebits: List<OverviewEntry>): Bucket {
        if (e.isIncome && e.intoSavings && e.category in SAVINGS_DEPOSIT_CATEGORIES) {
            val paidAsInvestment = investmentDebits.any {
                it.amountPaise == e.amountPaise && kotlin.math.abs(it.timestamp - e.timestamp) <= 3 * DAY
            }
            return if (paidAsInvestment) Bucket.MOVED else Bucket.INVESTED
        }
        if (e.category == Categorizer.CARD_BILL) return Bucket.CARD_BILL
        if (e.category in Categorizer.NON_SPEND_CATEGORIES) return Bucket.MOVED
        return when {
            !e.isIncome && e.category == INVESTMENTS -> Bucket.INVESTED
            !e.isIncome -> Bucket.SPENT
            e.category == REFUND -> Bucket.REFUND
            countsAsIncome(e.isIncome, e.category, e.userSet) -> Bucket.INCOME
            else -> Bucket.MOVED
        }
    }

    fun totals(entries: List<OverviewEntry>, buckets: Map<Long, Bucket> = buckets(entries)): OverviewTotals {
        fun sum(b: Bucket) = entries.filter { buckets[it.id] == b }.sumOf { it.amountPaise }
        // A bill is usually seen twice: paid from the bank, and received by the card. Either side
        // can be missing (an alert went to another mailbox), so the larger side is the total.
        val cardBills = entries.filter { buckets[it.id] == Bucket.CARD_BILL }
        return OverviewTotals(
            incomePaise = sum(Bucket.INCOME),
            spentPaise = (sum(Bucket.SPENT) - sum(Bucket.REFUND)).coerceAtLeast(0),
            investedPaise = sum(Bucket.INVESTED),
            movedCount = entries.count { buckets[it.id] == Bucket.MOVED },
            cardBillPaise = cardBills.filter { !it.isIncome }.sumOf { it.amountPaise }
                .coerceAtLeast(cardBills.filter { it.isIncome }.sumOf { it.amountPaise }),
            cardBillCount = maxOf(cardBills.count { !it.isIncome }, cardBills.count { it.isIncome }),
        )
    }

    /**
     * The last-month entries to compare [month] against. For the month in progress that is the
     * same day range of last month (1–5 Dec against 1–5 Nov), so a half month isn't compared
     * with a whole one. Past months compare whole month to whole month.
     */
    fun comparisonWindow(
        previous: List<OverviewEntry>,
        month: YearMonth,
        today: LocalDate,
        zone: ZoneId,
    ): List<OverviewEntry> {
        if (YearMonth.from(today) != month || today.dayOfMonth == month.lengthOfMonth()) return previous
        val lastDay = today.dayOfMonth
        return previous.filter { dayOf(it, zone).dayOfMonth <= lastDay }
    }

    /** Percent change from [before] to [now]; null when there is nothing to compare with. */
    fun percentChange(now: Long, before: Long): Int? {
        if (before == 0L) return null
        return Math.round((now - before) * 100.0 / kotlin.math.abs(before)).toInt()
    }

    /**
     * Ids of salary credits: income categorised Salary, or a credit of at least ₹10,000 from a
     * payer who paid that much in at least 3 different months (a salary the bank didn't label).
     */
    fun salaryIds(history: List<OverviewEntry>, zone: ZoneId): Set<Long> {
        val incomes = history.filter { it.isIncome && it.category !in Categorizer.NON_SPEND_CATEGORIES && !it.intoSavings }
        val labelled = incomes.filter { it.category == SALARY }.map { it.id }.toSet()
        val big = incomes.filter { it.amountPaise >= 10_000_00 && it.merchant.isNotBlank() && it.category != REFUND }
        val recurring = big.groupBy { it.merchant.trim().lowercase() }
            .filterValues { list -> list.map { YearMonth.from(dayOf(it, zone)) }.toSet().size >= 3 }
            .values.flatten().map { it.id }
        return labelled + recurring
    }

    /**
     * The day of the month salary usually arrives, from the salary credits in [history] (the
     * biggest one per month), or null with fewer than 2 months to go on.
     */
    fun usualSalaryDay(history: List<OverviewEntry>, zone: ZoneId): Int? {
        val ids = salaryIds(history, zone)
        val perMonth = history.filter { it.id in ids }
            .groupBy { YearMonth.from(dayOf(it, zone)) }
            .map { (_, list) -> dayOf(list.maxBy { it.amountPaise }, zone).dayOfMonth }
            .sorted()
        if (perMonth.size < 2) return null
        return perMonth[perMonth.size / 2]
    }

    fun dayOf(e: OverviewEntry, zone: ZoneId): LocalDate = Instant.ofEpochMilli(e.timestamp).atZone(zone).toLocalDate()

    /** "1st", "2nd", "23rd", "30th". */
    fun ordinal(day: Int): String {
        val suffix = if (day in 11..13) "th" else when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$day$suffix"
    }
}
