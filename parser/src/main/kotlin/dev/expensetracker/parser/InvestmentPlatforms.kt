package dev.expensetracker.parser

/**
 * The investment platform (Paytm Money, Groww, Wint Wealth) an email or bank alert is about, for
 * the label shown on investments. Null when the text names none (e.g. a bank's BSE SIP debit).
 */
object InvestmentPlatforms {
    private val PLATFORMS = listOf(
        "Paytm Money" to Regex("""\bpaytm\s?money\b""", RegexOption.IGNORE_CASE),
        "Groww" to Regex("""\bgroww\b""", RegexOption.IGNORE_CASE),
        "Wint Wealth" to Regex("""\bwint\s?wealth\b""", RegexOption.IGNORE_CASE),
    )

    fun of(text: String): String? = PLATFORMS.firstOrNull { it.second.containsMatchIn(text) }?.first
}
