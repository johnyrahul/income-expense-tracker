package dev.expensetracker.parser

/**
 * A broker's confirmation of a mutual fund order ("Order Sent to AMC", "Investment Successful").
 * It isn't a transaction of its own: the bank already reported the debit (e.g. "ACH-DR-BD-BSE
 * Limited"). It only tells which fund that debit bought, so the debit can be named after it.
 */
data class FundOrder(val amountPaise: Long, val fund: String)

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

    fun parse(text: String): FundOrder? {
        if (!ORDER.containsMatchIn(text)) return null
        val amount = AMOUNT.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise) ?: return null
        val fund = FUND.find(text)?.groupValues?.get(1)?.let(::tidy) ?: return null
        if (amount <= 0) return null
        return FundOrder(amount, fund)
    }

    /** "Direct- Growth" and "Direct-Growth" read the same; spaces are squeezed. */
    private fun tidy(name: String) = name
        .replace(Regex("""\s*-\s*"""), " - ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** A debit already named after a fund needs no other name. */
    fun namesAFund(merchant: String?) = merchant != null && FUND.containsMatchIn(merchant)
}
