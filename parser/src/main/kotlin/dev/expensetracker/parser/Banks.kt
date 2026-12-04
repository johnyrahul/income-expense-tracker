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
        "Yes Bank" to listOf("yesbnk", "yesbank", "yes bank"),
        "IDFC First" to listOf("idfcfb", "idfcbk", "idfc"),
        "Federal" to listOf("fedbnk", "federal bank", "federalbank"),
        "Bank of Baroda" to listOf("bobtxn", "bobsms", "bank of baroda", "bankofbaroda"),
        "PNB" to listOf("pnbsms", "punjab national", "pnb"),
        "Canara" to listOf("canbnk", "canara"),
        "Union Bank" to listOf("unionb", "union bank"),
        "AU Bank" to listOf("aubank", "au small finance", "au bank"),
        "RBL" to listOf("rblbnk", "rbl bank", "rblcard"),
        "Amex" to listOf("amexin", "american express"),
        "OneCard" to listOf("onecrd", "onecard"),
        "Paytm Payments Bank" to listOf("paytmb", "paytm payments bank"),
        "Airtel Payments Bank" to listOf("airbnk", "airtel payments bank"),
    )

    fun detect(sender: String?, text: String): String? {
        val s = sender?.lowercase().orEmpty()
        if (s.isNotEmpty()) {
            for ((name, keys) in BANKS) if (keys.any { s.contains(it.replace(" ", "")) || s.contains(it) }) return name
        }
        val t = text.lowercase()
        for ((name, keys) in BANKS) {
            if (keys.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(t) }) return name
        }
        return null
    }
}
