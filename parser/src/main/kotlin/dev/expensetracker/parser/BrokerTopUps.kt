package dev.expensetracker.parser

/**
 * A broker's email about money added to the trading account (Paytm Money "Funds Added
 * Successfully", "Payment to Trading Account Failed"). A successful top-up is the record of money
 * put into stocks or ETFs, an investment; the bank's UPI debit to the broker for it is the same
 * payment. A failed one means the bank debit, if any, is coming back.
 */
data class BrokerTopUp(
    val amountPaise: Long,
    val broker: String,
    val reference: String?,
    val failed: Boolean,
    /** Last 4 digits of the bank account the payment came from, when the email names it. */
    val fromAccountLast4: String? = null,
) {
    /** The payee shown for it. */
    val name get() = if (failed) "$broker top-up (failed)" else "$broker trading account"
}

object BrokerTopUps {

    private val PAYTM_MONEY = Regex("""\bpaytm money\b""", RegexOption.IGNORE_CASE)
    private const val AMOUNT = """(?:₹|rs\.?|inr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""
    private val ADDED = listOf(
        Regex("""\bfunds (have been )?added to your trading account\b.{0,120}?$AMOUNT\s*added successfully""", RegexOption.IGNORE_CASE),
        // Older template (subject "Rs. X added successfully").
        Regex("""\byour payment of\s*$AMOUNT\s*is successful\b[\s\S]{0,60}?\byou can now use this amount for investment""", RegexOption.IGNORE_CASE),
    )
    private val FAILED = Regex(
        """\btop[- ]?up request of\s*$AMOUNT\s*(?:has failed|is failed)""",
        RegexOption.IGNORE_CASE,
    )
    private val ACCOUNT = Regex("""\baccount number\s*:?\s*[0-9X*]*?([0-9]{4})\b""", RegexOption.IGNORE_CASE)
    private val REFERENCE = Regex("""\breference number\s*:?\s*([A-Z0-9]{8,})""", RegexOption.IGNORE_CASE)

    fun parse(text: String): BrokerTopUp? {
        if (!PAYTM_MONEY.containsMatchIn(text)) return null
        val (match, failed) = ADDED.firstNotNullOfOrNull { it.find(text) }?.let { it to false }
            ?: FAILED.find(text)?.let { it to true } ?: return null
        val amount = TransactionParser.toPaise(match.groupValues.last()) ?: return null
        if (amount <= 0) return null
        return BrokerTopUp(
            amount, "Paytm Money", REFERENCE.find(text)?.groupValues?.get(1), failed,
            fromAccountLast4 = ACCOUNT.find(text)?.groupValues?.get(1),
        )
    }

    /** A bank alert of a payment to the broker ("VPA ...brk@validicici (PAYTM MONEY LIMITED)"). */
    fun paysBroker(text: String) = PAYTM_MONEY.containsMatchIn(text)
}
