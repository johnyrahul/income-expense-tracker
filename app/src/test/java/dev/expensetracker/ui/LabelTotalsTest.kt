package dev.expensetracker.ui

import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.Sources
import dev.expensetracker.data.Txn
import dev.expensetracker.data.TxnWithAccount
import org.junit.Assert.assertEquals
import org.junit.Test

class LabelTotalsTest {
    private val card = Account(id = 1, name = "My card", bank = "AXIS", last4 = "1234", kind = AccountKinds.CREDIT_CARD)
    private val card2 = Account(id = 2, name = "Other card", bank = "HDFC", last4 = "5678", kind = AccountKinds.CREDIT_CARD)
    private val bank = Account(id = 3, name = "Salary account", bank = "AXIS", last4 = "9999", kind = AccountKinds.BANK)
    private val savings = Account(id = 4, name = "Girl child savings", bank = "SBI", last4 = "1111", kind = AccountKinds.BANK, isSavings = true)
    private var n = 0

    private fun t(account: Account?, rupees: Long, income: Boolean = false, merchant: String = "x", raw: String = "") = TxnWithAccount(
        Txn(
            amountPaise = rupees * 100, isIncome = income, timestamp = 0, merchant = merchant, category = "Shopping",
            needsReview = false, accountId = account?.id, mode = "UPI", source = Sources.MANUAL, sourceKey = "k${n++}",
            rawText = raw,
        ),
        account,
    )

    @Test fun spentGroupsByCardAndAccountNetOfRefunds() {
        val s = LabelTotals.spent(
            listOf(
                t(card, 500), t(card, 300), t(card, 100, income = true),
                t(card2, 2000),
                t(bank, 700),
                t(null, 150),
                // A refund on a card with no spend this month doesn't make a negative line.
                t(Account(id = 9, name = "Refund only", bank = "ICICI", last4 = "222", kind = AccountKinds.CREDIT_CARD), 50, income = true),
            ),
        )
        assertEquals(listOf("Other card" to 200_000L, "My card" to 70_000L), s.cards.map { it.name to it.paise })
        assertEquals(listOf("Salary account" to 70_000L), s.banks.map { it.name to it.paise })
        assertEquals(listOf(LabelTotals.NO_ACCOUNT to 15_000L), s.other.map { it.name to it.paise })
        assertEquals(355_000L, s.totalPaise)
        assertEquals(1L, s.cards[1].accountId)
    }

    @Test fun paidWithFilter() {
        assertEquals(true, PaidWith.CARD.matches(card))
        assertEquals(false, PaidWith.CARD.matches(bank))
        assertEquals(true, PaidWith.BANK.matches(bank))
        assertEquals(false, PaidWith.BANK.matches(null))
        assertEquals(true, PaidWith.ALL.matches(null))
    }

    @Test fun investedByPlatform() {
        val lines = LabelTotals.invested(
            listOf(
                t(bank, 1000, merchant = "Paytm Money"),
                t(bank, 500, raw = "Units allotted via Groww"),
                t(bank, 3000, merchant = "BD-BSE Limited"),
                t(savings, 2000, income = true),
            ),
        )
        assertEquals(
            listOf(LabelTotals.DIRECT to 300_000L, "Girl child savings" to 200_000L, "Paytm Money" to 100_000L, "Groww" to 50_000L),
            lines.map { it.name to it.paise },
        )
    }
}
