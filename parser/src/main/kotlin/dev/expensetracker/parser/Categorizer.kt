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
    const val LOCAL_SHOP = "Local Shop"
    const val SERVICES = "Services"
    /** Spends paid through a payment app (CRED's "Dreamplug") whose purpose the alert doesn't say. */
    const val PAYMENTS = "Payments"
    /** Money lent to someone, or paid back by them: it comes back, so it isn't spending or income. */
    const val LENDING = "Lending"
    const val INTEREST = "Interest"

    /** Money moving between the user's own accounts. Shown, but left out of income/expense totals. */
    val NON_SPEND_CATEGORIES = setOf(CARD_BILL, SELF_TRANSFER, LENDING)

    val EXPENSE_CATEGORIES = listOf(
        "Food & Dining", "Groceries", "Shopping", "Transport", "Fuel", "Bills & Utilities",
        "Rent", "Entertainment", "Health", "Travel", "Education", "EMI & Loans",
        "Investments", "Insurance", "Cash Withdrawal", "Personal Care", "Gifts & Donations",
        LOCAL_SHOP, SERVICES, PAYMENTS,
        TRANSFERS, LENDING, CARD_BILL, SELF_TRANSFER, OTHER,
    )
    val INCOME_CATEGORIES = listOf(
        "Salary", MonthOverview.DIVIDEND, "Refund", "Interest", "Investments", "Business", TRANSFERS, LENDING, CARD_BILL, SELF_TRANSFER, OTHER,
    )

    private val EXPENSE_RULES: List<Pair<String, List<String>>> = listOf(
        "Food & Dining" to listOf("swiggy", "zomato", "restaurant", "cafe", "dominos", "domino's", "pizza", "mcdonald", "kfc", "starbucks", "burger", "eatsure", "chaayos", "haldiram", "biryani", "bakery", "food",
            // Kerala "hotels" are restaurants; card alerts cut names short ("MALABAR PRIME REST").
            "hotel", "resta", "rest", "bakes", "cakes", "sweets"),
        "Groceries" to listOf("bigbasket", "blinkit", "zepto", "dmart", "instamart", "grocery", "grofers", "jiomart", "more retail", "reliance fresh", "spencer", "nature's basket", "supermarket", "super market", "kirana", "bbnow",
            "stores", "margin free", "margin fre", "marginfree", "fruits", "vegetables", "vegitables", "provision"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "meesho", "nykaa", "tata cliq", "croma", "reliance digital", "decathlon", "ikea", "lifestyle", "westside", "zara", "h&m", "uniqlo", "lenskart"),
        "Fuel" to listOf("petrol", "fuel", "hpcl", "bpcl", "indian oil", "iocl", "shell", "nayara", "filling station", "fuels", "petro"),
        "Transport" to listOf("uber", "ola", "rapido", "metro", "irctc", "redbus", "fastag", "toll", "parking", "namma yatri", "bmtc", "best bus", "national highways", "nhai"),
        "Bills & Utilities" to listOf("electricity", "bescom", "tneb", "msedcl", "tata power", "adani elec", "airtel", "jio", "vodafone", "bsnl", "broadband", "act fibernet", "recharge", "dth", "tata play", "water bill", "indane", "bharatgas", "hp gas", "postpaid", "bill pay", "billdesk", "bbps",
            "air fiber", "airfiber", "fiber",
            // Software subscriptions.
            "anthropic", "openai", "chatgpt", "github", "google one", "google workspace", "microsoft 365", "adobe", "icloud", "dropbox",
            // Bank account charges (user's choice, 2026-12-08).
            "ser chgs", "service charge", "service charges", "aqb", "sms chgs", "sms charges"),
        "Rent" to listOf("rent", "nobroker", "housing.com", "maintenance"),
        "Entertainment" to listOf("netflix", "spotify", "hotstar", "prime video", "primevideo", "bookmyshow", "pvr", "inox", "youtube", "sonyliv", "zee5", "jiocinema", "steam", "playstation"),
        "Health" to listOf("pharmacy", "apollo", "medplus", "hospital", "clinic", "1mg", "pharmeasy", "netmeds", "diagnostic", "practo", "cult.fit", "cultfit", "gym",
            "medical", "medicals", "medic", "med", "dental", "eye cli", "eye care"),
        "Travel" to listOf("makemytrip", "goibibo", "cleartrip", "indigo", "air india", "vistara", "akasa", "spicejet", "oyo", "airbnb", "booking.com", "yatra", "ixigo"),
        "Education" to listOf("school", "college", "university", "udemy", "coursera", "byju", "unacademy", "tuition"),
        "EMI & Loans" to listOf("emi", "loan", "bajaj fin", "nach", "ach d"),
        "Investments" to listOf("zerodha", "groww", "upstox", "mutual fund", "nps", "kuvera", "indmoney", "smallcase", "ppf", "angel one", "iccl", "nse clearing", "bse",
            // Money added to a broker's trading account (bought stocks or ETFs with it).
            "paytm money", "5paisa", "kotak securities", "icici securities", "hdfc securities", "motilal oswal",
            // LIC policies are savings plans, so the premium is an investment (user's choice, 2026-12-08).
            "lic of india", "life insurance corporation"),
        "Insurance" to listOf("insurance", "policybazaar", "hdfc life", "icici pru", "star health", "acko"),
        PAYMENTS to listOf("dreamplug"),
        "Personal Care" to listOf("salon", "urban company", "urbanclap", "spa"),
        "Cash Withdrawal" to listOf("atm", "cash withdrawal", "withdrawn"),
    )

    private val INCOME_RULES: List<Pair<String, List<String>>> = listOf(
        "Salary" to listOf("salary", "sal for", "payroll", "sal cr", "rzpx"),
        "Refund" to listOf(
            "refund", "reversal", "reversed", "cashback",
            // Money back from a shop, or an insurance claim: it offsets spending, it isn't income.
            "flipkart", "amazon", "myntra", "lombard", "insurance", "claim", "star health", "hdfc ergo",
        ),
        "Interest" to listOf("interest", "int.pd", "int pd", "int cr"),
        MonthOverview.DIVIDEND to listOf("dividend", "div pay", "divpay"),
        "Investments" to listOf("redemption", "zerodha", "groww", "mutual fund", "paytm money"),
    )

    fun categorize(txn: ParsedTransaction, rawText: String): CategoryGuess {
        // Footers ("update your number at the nearest ATM or branch") aren't about the payment.
        val guess = categorizeAll(txn, TransactionParser.stripBoilerplate(rawText))
        // Anything paid with a credit card (UPI on RuPay included) is spending, never a transfer.
        if (txn.accountKind == AccountKind.CREDIT_CARD && txn.type == TxnType.DEBIT &&
            guess.category in setOf(TRANSFERS, SELF_TRANSFER)
        ) return CategoryGuess(OTHER, confident = false)
        return guess
    }

    private fun categorizeAll(txn: ParsedTransaction, rawText: String): CategoryGuess {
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
        """\b(\w*mf|mutual\s*fund|\w*amc|asset management|sip|iccl|indian clearing|bse(?:\s+limited)?|bse\s*(star)?\s*mf|bsestarmf|nse\s*clearing|cams|kfin\w*|groww|zerodha|kuvera|paytm money|nps|pension|lic of india|life insurance corporation)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun categorizeByRules(txn: ParsedTransaction, rawText: String): CategoryGuess {

        val merchant = " ${txn.merchant.orEmpty()} ".lowercase()
        // "call our toll free number" is not a toll payment.
        val text = " $rawText ".lowercase().replace(Regex("""toll[- ]?free"""), " ")
        val rules = if (txn.type == TxnType.DEBIT) EXPENSE_RULES else INCOME_RULES

        // A keyword in the merchant name is a strong signal.
        match(rules, merchant)?.let { return CategoryGuess(it, confident = true) }
        if (txn.type == TxnType.DEBIT && txn.mode == PaymentMode.ATM) return CategoryGuess("Cash Withdrawal", true)
        // "NAIR STORE": most often a provision store, but a brand's store ("MOTOROLA STORE") isn't, so ask.
        if (txn.type == TxnType.DEBIT && STORE.containsMatchIn(merchant)) return CategoryGuess("Groceries", confident = false)
        // A keyword elsewhere in the message: trusted unless the message names a different merchant.
        match(rules, text)?.let {
            // Payroll services (RazorpayX "RZPX") also pay out small refunds: only a large credit is surely salary.
            if (it == "Salary" && txn.amountPaise < MIN_SALARY_PAISE) return CategoryGuess(it, confident = false)
            return CategoryGuess(it, confident = txn.type == TxnType.CREDIT || txn.merchant.isNullOrBlank())
        }

        // Card spends (including RuPay cards on UPI) go to a merchant, never a personal transfer.
        if (txn.accountKind == AccountKind.CREDIT_CARD) {
            // A card paying a person's name is a small shop's QR code: a small one on UPI is surely
            // that. Some card alerts don't say UPI (Scapia's), but a cut-short business name
            // ("DREAMPLUG T") also looks like a person's there, so ask (the answer is remembered).
            if (txn.type == TxnType.DEBIT && looksLikePerson(txn.merchant)) {
                return CategoryGuess(LOCAL_SHOP, confident = txn.mode == PaymentMode.UPI && txn.amountPaise < SMALL_SHOP_PAISE)
            }
            return CategoryGuess(OTHER, confident = false)
        }

        // "debited ... on account of outward fund transfer" (DCB) names no payee: a transfer, to review.
        if (txn.type == TxnType.DEBIT && txn.accountKind == AccountKind.BANK && txn.merchant.isNullOrBlank() && FUND_TRANSFER.containsMatchIn(rawText)) {
            return CategoryGuess(TRANSFERS, confident = false)
        }

        // UPI/IMPS/NEFT to or from a person: a transfer. To an unknown business: ask.
        // ("Sent Rs.X From HDFC Bank A/C *1234 To NAME" names no mode: still a bank transfer.)
        if (txn.mode in setOf(PaymentMode.UPI, PaymentMode.IMPS, PaymentMode.NEFT, PaymentMode.RTGS) ||
            (txn.mode == PaymentMode.OTHER && txn.accountKind == AccountKind.BANK && looksLikePerson(txn.merchant))
        ) {
            // Paying a person could be spending, a transfer to your own account or a card bill:
            // only the user knows, so ask (their answer is remembered per payee).
            if (P2M.containsMatchIn(rawText)) return CategoryGuess(OTHER, confident = false)
            return CategoryGuess(TRANSFERS, confident = false)
        }
        return CategoryGuess(OTHER, confident = false)
    }

    private const val MIN_SALARY_PAISE = 10_000_00L
    private const val SMALL_SHOP_PAISE = 2_000_00L

    private val STORE = Regex("""(?<![a-z])store(?![a-z])""")
    private val FUND_TRANSFER = Regex("""\b(outward\s+)?fund\s+transfer\b""", RegexOption.IGNORE_CASE)
    private val P2M = Regex("""\bupi/p2m/""", RegexOption.IGNORE_CASE)
    private val BUSINESS_WORD = Regex(
        """\b(store|stores|mart|enterprises?|traders?|trading|medicals?|pharma\w*|pvt|private|ltd|limited|llp|services?|hotel|restaurant|bakery|shop|agency|agencies|cent(re|er)|industries|solutions|tech\w*|motors|foods?|hospital|clinic|stall|general|super ?market|payments?|bank|india|co)\b|@|\d""",
        RegexOption.IGNORE_CASE,
    )

    /** "RAMESH KUMAR", "Priya S": two to four words of letters, no business words, digits or handles. */
    private fun looksLikePerson(name: String?): Boolean {
        val n = name?.trim().orEmpty()
        if (n.isEmpty() || BUSINESS_WORD.containsMatchIn(n)) return false
        val words = n.split(Regex("""\s+"""))
        return words.size in 2..4 && words.all { w -> w.all { it.isLetter() || it == '.' } }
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
