package dev.expensetracker.parser

/** Maps SMS sender ids / email domains / message text to a short bank name. */
object Banks {
    /** Banks and the sender parts / words that name them, from rules.txt, in order. */
    private val BANKS: List<Pair<String, List<String>>> by lazy { Rules.banks.map { it.name to it.keywords } }

    /** Each bank's words as one whole-word pattern, for finding the bank in an alert's text. */
    private val BANK_WORDS: List<Pair<String, Regex>> by lazy {
        BANKS.map { (name, keys) -> name to Regex("""\b(?:${keys.joinToString("|") { Regex.escape(it) }})\b""") }
    }

    private val LINKS_AND_UPI_IDS = Regex("""\S+@\S+|https?://\S+""")

    /**
     * UPI app senders (e.g. SBI Pay's "SBIUPI") report payments for accounts at any bank,
     * so they don't tell which bank the account is at.
     */
    private val UPI_APP_SENDERS: List<String> by lazy { Rules.upiAppSenders }

    fun isUpiAppSender(sender: String?): Boolean {
        val s = sender?.lowercase().orEmpty()
        return UPI_APP_SENDERS.any { s.contains(it) }
    }

    fun detect(sender: String?, text: String): String? {
        if (isUpiAppSender(sender)) return null
        val s = sender?.lowercase().orEmpty()
        if (s.isNotEmpty()) {
            for ((name, keys) in BANKS) if (keys.any { s.contains(it.replace(" ", "")) || s.contains(it) }) return name
        }
        // Leave out UPI IDs and links: "from goog-payments@axisbank" names the payer's bank, not yours.
        val t = text.lowercase().replace(LINKS_AND_UPI_IDS, " ")
        return BANK_WORDS.firstOrNull { (_, words) -> words.containsMatchIn(t) }?.first
    }
}
