package dev.expensetracker.ui

import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.parser.InvestmentPlatforms

/** How a spend was paid: the Transactions tab's "Paid with" filter on Spent. */
enum class PaidWith(val label: String, val tag: String) {
    ALL("All", "paidAll"),
    CARD("Credit cards", "paidCard"),
    BANK("Bank accounts", "paidBank"),
    ;

    fun matches(account: Account?): Boolean = this == ALL || paidWithOf(account) == this

    companion object {
        /** CARD or BANK for a credit card or bank account; null for cash, FASTag/wallet or no account. */
        fun paidWithOf(account: Account?): PaidWith? = when (account?.kind) {
            AccountKinds.CREDIT_CARD -> CARD
            AccountKinds.BANK -> BANK
            else -> null
        }
    }
}

/** One line of an Overview breakdown: a card, an account or an investment platform. */
data class LabelTotal(val name: String, val paise: Long, val accountId: Long? = null)

/** The month's spending split by the card or account it was paid with. */
data class SpendByAccount(
    val cards: List<LabelTotal> = emptyList(),
    val banks: List<LabelTotal> = emptyList(),
    /** Cash, manual entries without an account, FASTag/wallet. */
    val other: List<LabelTotal> = emptyList(),
) {
    val cardsPaise get() = cards.sumOf { it.paise }
    val banksPaise get() = banks.sumOf { it.paise }
    val totalPaise get() = cardsPaise + banksPaise + other.sumOf { it.paise }
    val isEmpty get() = cards.isEmpty() && banks.isEmpty() && other.isEmpty()
}

object LabelTotals {
    const val NO_ACCOUNT = "Cash / manual"
    const val DIRECT = "Direct from bank"

    /** Net spend of [items] (debits minus refunds), never below zero. */
    fun netSpent(items: List<TxnWithAccount>): Long =
        (items.filter { !it.txn.isIncome }.sumOf { it.txn.amountPaise } -
            items.filter { it.txn.isIncome }.sumOf { it.txn.amountPaise }).coerceAtLeast(0)

    /**
     * [spent] = the month's Spent list (spends and the refunds netted against them), grouped by
     * account, biggest first. Each account shows its spends minus its refunds; accounts that
     * come out at zero or below are left out.
     */
    fun spent(spent: List<TxnWithAccount>): SpendByAccount {
        val lines = spent.groupBy { it.account?.id }.mapNotNull { (id, list) ->
            val net = netSpent(list)
            if (net <= 0) return@mapNotNull null
            val account = list.first().account
            Triple(PaidWith.paidWithOf(account), LabelTotal(account?.name ?: NO_ACCOUNT, net, id), account)
        }
        fun of(kind: PaidWith?) = lines.filter { it.first == kind }.map { it.second }.sortedByDescending { it.paise }
        return SpendByAccount(of(PaidWith.CARD), of(PaidWith.BANK), of(null))
    }

    /** The platform an investment was made on, its savings account (e.g. Sukanya), else [DIRECT]. */
    fun platformOf(t: TxnWithAccount): String =
        InvestmentPlatforms.of("${t.txn.merchant} ${t.txn.rawText}")
            ?: t.account?.takeIf { it.isSavings }?.name
            ?: DIRECT

    /** [invested] = the month's Invested list, by platform, biggest first. */
    fun invested(invested: List<TxnWithAccount>): List<LabelTotal> =
        invested.groupBy { platformOf(it) }
            .map { (name, list) -> LabelTotal(name, list.sumOf { it.txn.amountPaise }) }
            .filter { it.paise > 0 }
            .sortedByDescending { it.paise }
}
