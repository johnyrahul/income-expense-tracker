package dev.expensetracker.parser

/**
 * Bond platform emails (Wint Wealth templates): purchases (SIP instalments and completed orders)
 * and payouts (monthly interest, with amortised principal on some bonds). The money moves through
 * the demat-linked bank account, whose alerts may not reach Gmail, so these emails are the record.
 */
object BondPlatformEmails {

    /** Money put into a bond. A SIP's payment and its settlement email are the same purchase. */
    data class Purchase(val amountPaise: Long, val product: String, val orderId: String?)

    /** A payout: interest after TDS (income) and principal repaid (the user's own money back). */
    data class Payout(val interestPaise: Long, val principalPaise: Long, val product: String)

    private const val STAR = """\*?"""
    private const val AMT = """₹\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""

    /** "Your SIP instalment of ₹9980.92 has been successfully invested in Manba Finance." */
    private val SIP_PAID = Regex(
        """\bsip instalment of\s*$STAR\s*$AMT\s*$STAR\s*has been successfully invested in\s*$STAR\s*(.+?)\s*$STAR\s*\.""",
        RegexOption.IGNORE_CASE,
    )

    /** "Your Investment in Manba Finance has been completed." … "TOTAL INVESTMENT AMOUNT … ₹ 9980.92" */
    private val COMPLETED = Regex(
        """\byour investment in\s*$STAR\s*(.+?)\s*$STAR\s*has been completed\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TOTAL_INVESTMENT = Regex("""\btotal investment amount\b[^₹]{0,80}$AMT""", RegexOption.IGNORE_CASE)
    private val TOTAL_CONSIDERATION = Regex("""\btotal consideration\b[^₹]{0,40}$AMT""", RegexOption.IGNORE_CASE)
    private val ORDER_ID = Regex("""\border id\b[\s*|:]*(\d{4,})""", RegexOption.IGNORE_CASE)

    /** "… Interest for your investment in Whizdm Finance Pool has been credited to your Demat-linked bank account." */
    private val PAYOUT = Regex(
        """\binterest\s*$STAR\s*for your investment in\s*$STAR\s*(.+?)\s*$STAR\s*has been credited to your\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TOTAL_CREDITED = Regex("""\btotal amount credited\b[\s*:]*$AMT""", RegexOption.IGNORE_CASE)
    private val PRINCIPAL_CREDITED = Regex("""\bprincipal amount credited\b[\s*|:]*$AMT""", RegexOption.IGNORE_CASE)
    private val INTEREST_CREDITED = Regex("""\binterest amount credited\b[\s*|:]*$AMT""", RegexOption.IGNORE_CASE)

    fun parsePurchase(text: String): Purchase? {
        SIP_PAID.find(text)?.let { m ->
            val amount = TransactionParser.toPaise(m.groupValues[1]) ?: return null
            if (amount <= 0) return null
            return Purchase(amount, tidy(m.groupValues[2]) ?: return null, null)
        }
        val done = COMPLETED.find(text) ?: return null
        val amount = (TOTAL_INVESTMENT.find(text) ?: TOTAL_CONSIDERATION.find(text))
            ?.groupValues?.get(1)?.let(TransactionParser::toPaise) ?: return null
        if (amount <= 0) return null
        return Purchase(amount, tidy(done.groupValues[1]) ?: return null, ORDER_ID.find(text)?.groupValues?.get(1))
    }

    fun parsePayout(text: String): Payout? {
        val m = PAYOUT.find(text) ?: return null
        val product = tidy(m.groupValues[1]) ?: return null
        val total = TOTAL_CREDITED.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise) ?: return null
        if (total <= 0) return null
        val principal = PRINCIPAL_CREDITED.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise) ?: 0L
        val interest = INTEREST_CREDITED.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise)
            ?: (total - principal)
        // The parts must add up to what was credited; otherwise it's all counted as interest.
        if (principal <= 0 || principal >= total || kotlin.math.abs(principal + interest - total) > 100) {
            return Payout(total, 0, product)
        }
        return Payout(total - principal, principal, product)
    }

    fun isBondEmail(text: String) = parsePurchase(text) != null || parsePayout(text) != null

    private fun tidy(name: String): String? =
        name.replace("*", "").replace(Regex("""\s+"""), " ").trim().trimEnd('.').takeIf { it.isNotBlank() && it.length <= 80 }
}
