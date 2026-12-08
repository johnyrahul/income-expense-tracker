package dev.expensetracker.parser

/**
 * A platform's "units allocated" email for a mutual fund purchase (Groww: "SIP: Units allocated",
 * "One-time investment: Units allocated"). Unlike a [FundOrder] it is a transaction of its own:
 * the bank often sends no alert for the debit (UPI Autopay), so this is the only record of it.
 * When the bank does report the debit, the two are one payment (see [paidBy]).
 */
data class FundAllotment(
    /** The amount invested. The bank debit is a little more: stamp duty is taken first. */
    val amountPaise: Long,
    /** Fund name without the plan ("PGIM India Midcap Opportunities Fund"). */
    val fund: String,
    val orderId: String?,
    val isSip: Boolean,
)

object FundAllotments {

    private val ALLOTTED = Regex("""\bunits?\s+(?:have\s+been\s+|were\s+)?allo(?:c|t)ated\b""", RegexOption.IGNORE_CASE)
    private const val SEP = """[\s|:]*"""
    private val SCHEME = Regex(
        """\bscheme\s+name$SEP(.+?)$SEP\b(sip\s+amount|investment\s+amount|instalment\s+amount|installment\s+amount|amount)$SEP(?:₹|rs\.?|inr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )
    private val ORDER_ID = Regex("""\border\s+id$SEP([A-Z0-9]{6,})""", RegexOption.IGNORE_CASE)
    private val PLAN = Regex("""\s*-?\s*\b(?:direct|regular)\b.*$""", RegexOption.IGNORE_CASE)

    /** Short words in all-caps fund names that are names, not words ("PGIM", "SBI", "ETF"). */
    private val ACRONYMS = setOf(
        "SBI", "HDFC", "ICICI", "PGIM", "UTI", "DSP", "HSBC", "BNP", "EV", "ETF", "FOF", "ELSS", "IDCW",
        "LIC", "PSU", "CPSE", "MNC", "IT", "US", "ESG", "NFO", "BSE", "NSE", "IDFC", "JM", "ITI", "PPFAS", "AMC",
    )

    fun parse(text: String): FundAllotment? {
        if (!ALLOTTED.containsMatchIn(text)) return null
        val m = SCHEME.find(text) ?: return null
        val amount = TransactionParser.toPaise(m.groupValues[3]) ?: return null
        if (amount <= 0) return null
        val fund = tidy(m.groupValues[1]).ifBlank { return null }
        return FundAllotment(
            amountPaise = amount,
            fund = fund,
            orderId = ORDER_ID.find(text)?.groupValues?.get(1),
            isSip = m.groupValues[2].lowercase().startsWith("sip") || text.trimStart().startsWith("SIP", ignoreCase = true),
        )
    }

    /** True for the text of a units-allocated email (stored transactions and matches). */
    fun isAllotment(text: String) = parse(text) != null

    /**
     * The bank debit of [bankPaise] paid for an allotment of [allottedPaise]: the same, or a
     * little more (stamp duty is 0.005% of the amount; a rupee of rounding is allowed).
     */
    fun paidBy(allottedPaise: Long, bankPaise: Long): Boolean =
        bankPaise >= allottedPaise && bankPaise - allottedPaise <= allottedPaise / 2000 + 100

    /** The widest bank debit [paidBy] accepts, for searching. */
    fun maxDebitFor(allottedPaise: Long) = allottedPaise + allottedPaise / 2000 + 100

    /** The smallest allotment a bank debit of [bankPaise] could have paid for. */
    fun minAllotmentFor(bankPaise: Long) = bankPaise - bankPaise / 2000 - 100

    private fun tidy(raw: String): String {
        val name = raw.replace(PLAN, "").trim().trimEnd('-', ' ').replace(Regex("""\s+"""), " ")
        if (name.any { it.isLowerCase() }) return name
        return name.split(' ').joinToString(" ") { w ->
            if (w.uppercase() in ACRONYMS || w.none { it.isLetter() }) w
            else w.lowercase().replaceFirstChar { it.uppercase() }
        }
    }
}
