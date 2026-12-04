package dev.expensetracker.parser

/**
 * Keyword-based default categories. The app layers the user's own merchant rules on top,
 * so after one correction the same merchant is categorized confidently.
 */
object Categorizer {

    const val OTHER = "Other"
    const val CARD_BILL = "Credit Card Bill"
    const val SELF_TRANSFER = "Self Transfer"
    const val TRANSFERS = "Transfers"

    /** Money moving between the user's own accounts. Shown, but left out of income/expense totals. */
    val NON_SPEND_CATEGORIES = setOf(CARD_BILL, SELF_TRANSFER)

    val EXPENSE_CATEGORIES = listOf(
        "Food & Dining", "Groceries", "Shopping", "Transport", "Fuel", "Bills & Utilities",
        "Rent", "Entertainment", "Health", "Travel", "Education", "EMI & Loans",
        "Investments", "Insurance", "Cash Withdrawal", "Personal Care", "Gifts & Donations",
        TRANSFERS, CARD_BILL, SELF_TRANSFER, OTHER,
    )
    val INCOME_CATEGORIES = listOf(
        "Salary", "Refund", "Interest", "Investments", "Business", TRANSFERS, CARD_BILL, SELF_TRANSFER, OTHER,
    )

    private val EXPENSE_RULES: List<Pair<String, List<String>>> = listOf(
        "Food & Dining" to listOf("swiggy", "zomato", "restaurant", "cafe", "dominos", "domino's", "pizza", "mcdonald", "kfc", "starbucks", "burger", "eatsure", "chaayos", "haldiram", "biryani", "bakery", "food"),
        "Groceries" to listOf("bigbasket", "blinkit", "zepto", "dmart", "instamart", "grocery", "grofers", "jiomart", "more retail", "reliance fresh", "spencer", "nature's basket", "supermarket", "kirana", "bbnow"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "meesho", "nykaa", "tata cliq", "croma", "reliance digital", "decathlon", "ikea", "lifestyle", "westside", "zara", "h&m", "uniqlo", "lenskart"),
        "Fuel" to listOf("petrol", "fuel", "hpcl", "bpcl", "indian oil", "iocl", "shell", "nayara", "filling station"),
        "Transport" to listOf("uber", "ola", "rapido", "metro", "irctc", "redbus", "fastag", "parking", "namma yatri", "bmtc", "best bus"),
        "Bills & Utilities" to listOf("electricity", "bescom", "tneb", "msedcl", "tata power", "adani elec", "airtel", "jio", "vodafone", "bsnl", "broadband", "act fibernet", "recharge", "dth", "tata play", "water bill", "indane", "bharatgas", "hp gas", "postpaid", "bill pay", "billdesk", "bbps"),
        "Rent" to listOf("rent", "nobroker", "housing.com", "maintenance"),
        "Entertainment" to listOf("netflix", "spotify", "hotstar", "prime video", "primevideo", "bookmyshow", "pvr", "inox", "youtube", "sonyliv", "zee5", "jiocinema", "steam", "playstation"),
        "Health" to listOf("pharmacy", "apollo", "medplus", "hospital", "clinic", "1mg", "pharmeasy", "netmeds", "diagnostic", "practo", "cult.fit", "cultfit", "gym"),
        "Travel" to listOf("makemytrip", "goibibo", "cleartrip", "indigo", "air india", "vistara", "akasa", "spicejet", "oyo", "airbnb", "booking.com", "yatra", "ixigo", "hotel"),
        "Education" to listOf("school", "college", "university", "udemy", "coursera", "byju", "unacademy", "tuition"),
        "EMI & Loans" to listOf("emi", "loan", "bajaj fin", "nach", "ach d"),
        "Investments" to listOf("zerodha", "groww", "upstox", "mutual fund", "nps", "kuvera", "indmoney", "smallcase", "ppf", "angel one", "iccl", "nse clearing", "bse"),
        "Insurance" to listOf("insurance", "lic of india", "policybazaar", "hdfc life", "icici pru", "star health", "acko"),
        "Personal Care" to listOf("salon", "urban company", "urbanclap", "spa"),
        "Cash Withdrawal" to listOf("atm", "cash withdrawal", "withdrawn"),
    )

    private val INCOME_RULES: List<Pair<String, List<String>>> = listOf(
        "Salary" to listOf("salary", "sal for", "payroll", "sal cr"),
        "Refund" to listOf("refund", "reversal", "reversed", "cashback"),
        "Interest" to listOf("interest", "int.pd", "int pd", "int cr"),
        "Investments" to listOf("dividend", "redemption", "zerodha", "groww", "mutual fund"),
    )

    fun categorize(txn: ParsedTransaction, rawText: String): CategoryGuess {
        if (txn.isCardBillPayment) return CategoryGuess(CARD_BILL, confident = true)
        if (txn.isInvestment) return CategoryGuess("Investments", confident = true)
        // Paying a card bill through CRED/BBPS from a bank account: a transfer to your own card.
        if (txn.type == TxnType.DEBIT && CARD_BILL_PAYEE.containsMatchIn(" ${txn.merchant.orEmpty()} $rawText ")) {
            return CategoryGuess(CARD_BILL, confident = true)
        }
        // Topping up a FASTag/wallet moves your own money; the tolls paid from it are the spend.
        val lower = rawText.lowercase()
        if (txn.accountKind == AccountKind.WALLET && txn.type == TxnType.CREDIT) return CategoryGuess(SELF_TRANSFER, confident = true)
        if (txn.type == TxnType.DEBIT && "fastag" in lower && "recharge" in lower) return CategoryGuess(SELF_TRANSFER, confident = true)
        // Auto-debits (NACH/ACH mandates): SIPs to a fund house are investments; other standing
        // instructions (EMIs, insurance, ...) are categorized as usual but always go to review.
        if (txn.type == TxnType.DEBIT && NACH.containsMatchIn(rawText)) {
            if (FUND_PAYEE.containsMatchIn(rawText)) return CategoryGuess("Investments", confident = true)
            return categorizeByRules(txn, rawText).copy(confident = false)
        }
        return categorizeByRules(txn, rawText)
    }

    private val CARD_BILL_PAYEE = Regex(
        """\bcred(\s*club)?\b|\bcredclub\b|@cred\b|\bcred\.\w+@|\bbbps\b.{0,40}\bcard\b|\bto\s+(scapia|onecard|one card|uni cards?)\b|\bto\s+\w+(\s+bank)?\s+credit\s*card\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NACH = Regex("""\b(e-?nach|nach|ach\s*d|ach\s*-?\s*dr?|ecs|auto[- ]?debit|standing instruction|si\s+debit|mandate)\b""", RegexOption.IGNORE_CASE)
    private val FUND_PAYEE = Regex(
        """\b(\w*mf|mutual\s*fund|\w*amc|asset management|sip|iccl|indian clearing|bse(?:\s+limited)?|bse\s*(star)?\s*mf|bsestarmf|nse\s*clearing|cams|kfin\w*|groww|zerodha|kuvera|paytm money|nps|pension)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun categorizeByRules(txn: ParsedTransaction, rawText: String): CategoryGuess {

        val merchant = " ${txn.merchant.orEmpty()} ".lowercase()
        val text = " $rawText ".lowercase()
        val rules = if (txn.type == TxnType.DEBIT) EXPENSE_RULES else INCOME_RULES

        // A keyword in the merchant name is a strong signal.
        match(rules, merchant)?.let { return CategoryGuess(it, confident = true) }
        if (txn.type == TxnType.DEBIT && txn.mode == PaymentMode.ATM) return CategoryGuess("Cash Withdrawal", true)
        // A keyword elsewhere in the message is weaker: ask the user.
        match(rules, text)?.let { return CategoryGuess(it, confident = txn.type == TxnType.CREDIT) }

        // UPI/IMPS/NEFT to or from a person: probably a transfer, but could be anything.
        if (txn.mode in setOf(PaymentMode.UPI, PaymentMode.IMPS, PaymentMode.NEFT, PaymentMode.RTGS)) {
            return CategoryGuess(TRANSFERS, confident = false)
        }
        return CategoryGuess(OTHER, confident = false)
    }

    private fun match(rules: List<Pair<String, List<String>>>, haystack: String): String? {
        for ((category, keywords) in rules) {
            if (keywords.any { kw -> Regex("""(?<![a-z])${Regex.escape(kw)}(?![a-z])""").containsMatchIn(haystack) }) return category
        }
        return null
    }

    /** Normalizes a merchant name into a key for remembering the user's category choices. */
    fun merchantKey(merchant: String?): String? =
        merchant?.lowercase()?.replace(Regex("""[^a-z0-9@]+"""), " ")?.trim()?.takeIf { it.length >= 2 }
}
