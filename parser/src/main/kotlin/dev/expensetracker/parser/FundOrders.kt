package dev.expensetracker.parser

/**
 * A broker's confirmation of a mutual fund order (Paytm Money "Order Sent to AMC", "Investment
 * Successful"). It is the record of the purchase, named after the fund; when the bank also reports
 * the debit (e.g. "ACH-DR-BD-BSE Limited"), the two are merged into one payment.
 */
data class FundOrder(val amountPaise: Long, val fund: String, val reference: String? = null)

object FundOrders {

    private val ORDER = Regex(
        """\border sent to (the )?amc\b|\binvestment (has been )?successfully placed\b|\binvestments? (are |is )?successful\b|\binvestment successful\b""",
        RegexOption.IGNORE_CASE,
    )
    private val AMOUNT = Regex("""(?:₹|rs\.?|inr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)

    /** "HDFC Small Cap Fund Direct- Growth", "ICICI Prudential Nifty Next 50 Index Direct-Growth". */
    private val FUND = Regex(
        """(?<![\w.])((?:[A-Z0-9&][A-Za-z0-9&']*\s+){1,7}?(?:Fund|Index|ETF|FoF)(?:\s+[A-Za-z0-9&'.()]+){0,4}?\s*(?:Direct|Regular)\s*-?\s*(?:Plan\s*-?\s*)?(?:Growth|IDCW))""",
    )

    private val TXN_ID = Regex("""\btransaction id\s*:?\s*([A-Z0-9][A-Z0-9-]{5,})""", RegexOption.IGNORE_CASE)

    fun parse(text: String): FundOrder? {
        if (!ORDER.containsMatchIn(text)) return null
        val amount = AMOUNT.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise) ?: return null
        val fund = FUND.find(text)?.groupValues?.get(1)?.let(::tidy) ?: return null
        if (amount <= 0) return null
        return FundOrder(amount, fund, TXN_ID.find(text)?.groupValues?.get(1))
    }

    /** "Direct- Growth" and "Direct-Growth" read the same; spaces are squeezed. */
    private fun tidy(name: String) = name
        .replace(Regex("""\s*-\s*"""), " - ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** The first of an order's emails ("Order Sent to AMC"), rather than the later "successful" one. */
    fun isOrderSent(text: String) = ORDER_SENT.containsMatchIn(text)
    private val ORDER_SENT = Regex("""\border sent to (the )?amc\b""", RegexOption.IGNORE_CASE)

    /** A debit already named after a fund needs no other name. */
    fun namesAFund(merchant: String?) = merchant != null && FUND.containsMatchIn(merchant)
}
