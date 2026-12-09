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

    /** Keyword rules from rules.txt, each category's keywords compiled into one pattern. */
    private val EXPENSE_RULES: List<Pair<String, Regex>> by lazy { compile(Rules.expense) }
    private val INCOME_RULES: List<Pair<String, Regex>> by lazy { compile(Rules.income) }

    /** Whole-word match of any keyword: not preceded or followed by a letter. */
    private fun compile(rules: List<Rules.Named>) = rules.map { r ->
        r.name to Regex("""(?<![a-z])(?:${r.keywords.joinToString("|") { Regex.escape(it) }})(?![a-z])""")
    }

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
        val text = " $rawText ".lowercase().replace(TOLL_FREE, " ")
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

    private val WHITESPACE = Regex("""\s+""")
    private val NOT_KEY_CHARS = Regex("""[^a-z0-9@]+""")
    private val TOLL_FREE = Regex("""toll[- ]?free""")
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
        val words = n.split(WHITESPACE)
        return words.size in 2..4 && words.all { w -> w.all { it.isLetter() || it == '.' } }
    }

    private fun match(rules: List<Pair<String, Regex>>, haystack: String): String? =
        rules.firstOrNull { (_, pattern) -> pattern.containsMatchIn(haystack) }?.first

    /** Normalizes a merchant name into a key for remembering the user's category choices. */
    fun merchantKey(merchant: String?): String? =
        merchant?.lowercase()?.replace(NOT_KEY_CHARS, " ")?.trim()?.takeIf { it.length >= 2 }
}
