package dev.expensetracker.parser

/** Maps SMS sender ids / email domains / message text to a short bank name. */
object Banks {
    private val BANKS: List<Pair<String, List<String>>> = listOf(
        "HDFC" to listOf("hdfcbk", "hdfcbank", "hdfc bank", "hdfc"),
        "ICICI" to listOf("icicib", "icicit", "icicibank", "icici bank", "icici"),
        "SBI" to listOf("sbiinb", "sbiupi", "sbipsg", "cbssbi", "atmsbi", "sbicrd", "sbicard", "sbi card", "state bank", "sbi"),
        "Axis" to listOf("axisbk", "axisbank", "axis bank", "axis"),
        "Kotak" to listOf("kotakb", "kotak"),
        "IndusInd" to listOf("indusb", "indusind"),
        "Yes Bank" to listOf("yesbnk", "yesbak", "yesbank", "yes bank"),
        "IDFC First" to listOf("idfcfb", "idfcbk", "idfc"),
        "Federal" to listOf("fedbnk", "federal bank", "federalbank"),
        "Bank of Baroda" to listOf("bobtxn", "bobsms", "bank of baroda", "bankofbaroda"),
        "PNB" to listOf("pnbsms", "punjab national", "pnb"),
        "Canara" to listOf("canbnk", "canara"),
        "Union Bank" to listOf("unionb", "union bank"),
        "AU Bank" to listOf("aubank", "au small finance", "au bank"),
        "DCB Bank" to listOf("dcbbnk", "dcbank", "dcbbank", "dcb bank"),
        "RBL" to listOf("rblbnk", "rbl bank", "rblcard"),
        "Amex" to listOf("amexin", "american express"),
        "OneCard" to listOf("onecrd", "onecard"),
        "Paytm Payments Bank" to listOf("paytmb", "paytm payments bank"),
        "Airtel Payments Bank" to listOf("airbnk", "airtel payments bank"),
    )

    /**
     * UPI app senders (e.g. SBI Pay's "SBIUPI") report payments for accounts at any bank,
     * so they don't tell which bank the account is at.
     */
    private val UPI_APP_SENDERS = listOf("sbiupi")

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
        val t = text.lowercase().replace(Regex("""\S+@\S+|https?://\S+"""), " ")
        for ((name, keys) in BANKS) {
            if (keys.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(t) }) return name
        }
        return null
    }
}
