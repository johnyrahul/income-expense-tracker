package dev.expensetracker.data

import dev.expensetracker.parser.BillMatcher
import dev.expensetracker.parser.BillPayment
import dev.expensetracker.parser.BillStatement
import dev.expensetracker.parser.BillStatus
import dev.expensetracker.parser.CardBills
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A card statement with what has been paid towards it, for the Card bills screen. */
data class CardBill(
    val statement: CardStatement,
    /** "HDFC Card ••1234", or the name the user gave the card. */
    val cardName: String,
    val status: BillStatus,
    /** Paid towards it since the statement. */
    val paidPaise: Long,
    /** The payments counted (the card's payment-received alerts, or a bank debit / CRED payment). */
    val payments: List<TxnWithAccount>,
) {
    val total: Long? get() = statement.total
    val leftPaise: Long get() = ((total ?: 0) - paidPaise).coerceAtLeast(0)
    val dueDate: LocalDate? get() = statement.dueDate?.let(LocalDate::ofEpochDay)
    val statementDate: LocalDate get() = LocalDate.ofEpochDay(statement.statementDate)
    val isSettled: Boolean get() = status == BillStatus.PAID || status == BillStatus.NOTHING_DUE
}

object CardBillBuilder {
    /** How far back payments are read for matching. */
    const val PAYMENT_LOOKBACK_DAYS = 400L

    /**
     * Joins statements with the card bill payments made after them (see [BillMatcher]), newest
     * statement first. [payments] are transactions in the Credit Card Bill category.
     */
    fun build(
        statements: List<CardStatement>,
        payments: List<TxnWithAccount>,
        accounts: List<Account>,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<CardBill> {
        val byId = accounts.associateBy { it.id }
        val usable = payments.filter { it.account?.ownership != Ownership.NOT_MINE }
        fun day(ts: Long) = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        val billPayments = usable.mapNotNull { p ->
            val t = p.txn
            val kind = p.account?.kind
            when {
                // The card's own "payment received": counts for that card.
                t.isIncome && kind == AccountKinds.CREDIT_CARD -> BillPayment(t.id, t.amountPaise, day(t.timestamp), p.account!!.id)
                // A bank debit (or CRED) paying some card: matched by amount.
                !t.isIncome && kind != AccountKinds.CREDIT_CARD -> BillPayment(t.id, t.amountPaise, day(t.timestamp), null)
                else -> null
            }
        }
        val matched = BillMatcher.match(
            statements.map {
                BillStatement(it.id, it.accountId, LocalDate.ofEpochDay(it.statementDate), it.dueDate?.let(LocalDate::ofEpochDay), it.total)
            },
            billPayments,
        )
        val txnById = usable.associateBy { it.txn.id }
        return statements.sortedByDescending { it.statementDate }.map { s ->
            val paid = matched[s.id].orEmpty().mapNotNull { txnById[it] }
            val paidPaise = paid.sumOf { it.txn.amountPaise }
            CardBill(
                statement = s,
                cardName = cardName(s, s.accountId?.let(byId::get)),
                status = CardBills.status(s.total, paidPaise, s.dueDate?.let(LocalDate::ofEpochDay), today, s.userPaid),
                paidPaise = paidPaise,
                payments = paid,
            )
        }
    }

    private fun cardName(s: CardStatement, card: Account?): String = when {
        card != null -> card.name
        s.last4.isNotBlank() -> "${s.bank.ifBlank { "Card" }} Card ••${s.last4}"
        else -> "${s.bank.ifBlank { "Credit" }} card"
    }
}
