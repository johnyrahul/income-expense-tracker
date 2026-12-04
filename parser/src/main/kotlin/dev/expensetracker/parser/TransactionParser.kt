package dev.expensetracker.parser

import java.math.BigDecimal

/**
 * Rule-based parser for Indian bank / card / UPI transaction alerts (SMS and email).
 * Runs fully offline. Returns null for anything that is not a completed transaction
 * (OTPs, payment reminders, promotional offers, collect requests, etc).
 */
object TransactionParser {

    private val IGNORE_PATTERNS = listOf(
        Regex("""\botp\b""", RegexOption.IGNORE_CASE),
        Regex("""one[ -]time password""", RegexOption.IGNORE_CASE),
        Regex("""verification code""", RegexOption.IGNORE_CASE),
        Regex("""\bwill be (debited|credited|deducted)""", RegexOption.IGNORE_CASE),
        Regex("""\bis due\b|\bdue (date|on)\b|minimum amount due|total amount due""", RegexOption.IGNORE_CASE),
        Regex("""\bhas requested\b|\bcollect request\b|\brequested money\b|\bpayment request\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpre-?approved\b|\beligible for\b|\bget (up ?to )?(rs\.?|inr|₹)""", RegexOption.IGNORE_CASE),
        Regex("""\b(declined|failed|unsuccessful|reversed? request)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bbill (generated|statement)\b|\bstatement (is|has been) generated\b""", RegexOption.IGNORE_CASE),
    )

    // Verb forms only, so "credit card" / "debit card" don't count as a direction.
    private val DEBIT_WORDS = Regex(
        """\b(debited|debit of|spent|withdrawn|withdrawal|sent|paid|purchase[d]?|deducted|charged|transferred to|txn of|payment of .{0,40}? (made|done))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CREDIT_WORDS = Regex(
        """\b(credited|received|deposited|refund(ed)?|added to|cashback of|reversed)\b""",
        RegexOption.IGNORE_CASE,
    )

    private const val NUM = """(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)"""
    private val CURRENCY_AMOUNT = Regex("""(?:rs\.?|inr|₹)\s*:?\s*$NUM""", RegexOption.IGNORE_CASE)
    private val VERB_AMOUNT = Regex(
        """(?:debited|credited|withdrawn|spent|paid|sent)\s+(?:by|for|with|of)?\s*$NUM""",
        RegexOption.IGNORE_CASE,
    )
    private val BALANCE_CONTEXT = Regex("""(bal(ance)?|limit|lmt|avl|available)[^0-9]{0,20}$""", RegexOption.IGNORE_CASE)
    private val BALANCE = Regex(
        """(?:avl\.?\s*bal(?:ance)?|available\s+bal(?:ance)?|a/c\s+bal(?:ance)?|bal(?:ance)?)\s*(?:is|:|-)?\s*(?:rs\.?|inr|₹)?\s*:?\s*$NUM""",
        RegexOption.IGNORE_CASE,
    )
    private val ACCOUNT = Regex(
        """(?:a/?c|acct|account|card)(?:\s*(?:no\.?|number))?(?:\s*ending(?:\s*(?:with|in))?)?\s*[:.]?\s*(?:[x*#]+|\.{2,})\s*(\d{3,6})""",
        RegexOption.IGNORE_CASE,
    )
    private val ACCOUNT_FALLBACK = Regex("""\b[xX*]{2,}(\d{3,6})\b""")
    private val REFERENCE = Regex(
        """(?:upi\s*ref(?:\s*no)?|ref(?:erence)?\s*(?:no|number|id)?|rrn|txn\s*(?:id|no)|transaction\s*id|utr|imps\s*ref)\s*[:.#-]?\s*([A-Za-z0-9]{6,})""",
        RegexOption.IGNORE_CASE,
    )
    private val UPI_PATH = Regex("""UPI/(?:P2[AM]|CR|DR)?/?\d{6,}/([^/\s.]+)""", RegexOption.IGNORE_CASE)
    private val CREDIT_CARD = Regex("""\bcredit\s*card\b|\bcc\s*(no|ending|x)|\bavl\.?\s*(credit\s*)?(lmt|limit)\b|\bavailable\s+(credit\s+)?limit\b""", RegexOption.IGNORE_CASE)
    private val CARD_BILL = Regex(
        """(credit\s*card|\bcard)\s*(bill|payment|dues)|payment\s.{0,40}?(received|credited).{0,40}?card|towards\s.{0,30}?credit\s*card|\bcc\s*(bill|payment)|bbps.{0,30}credit\s*card""",
        RegexOption.IGNORE_CASE,
    )
    private val VPA = Regex("""\b([a-zA-Z0-9.\-_]{2,}@[a-zA-Z]{2,})\b""")

    // Words after which the merchant/payee name ends.
    private const val STOP = """(?=\s+(?:on|ref(?:no)?|refno|upi|via|using|avl|avbl|not|if|from|thru|through|with|dated|at|bal|info|call|sms|txn|transaction|is|has|clear|for|-)\b|\s*[.;(,]\s|\s*[;(]|\s*\.$|$)"""
    private val DEBIT_PAYEE = listOf(
        Regex("""\bat\s+([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:to|towards|trf to|transfer to|paid to|sent to)\s+(?:vpa\s+)?([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex(""";\s*([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\s+credited""", RegexOption.IGNORE_CASE),
        Regex("""\binfo[:\s]+([A-Za-z0-9][A-Za-z0-9&'.@_\-/ ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
    )
    private val CREDIT_PAYER = listOf(
        Regex("""\b(?:from|by)\s+(?:vpa\s+)?([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex(""";\s*([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\s+debited""", RegexOption.IGNORE_CASE),
    )
    private val NOT_A_NAME = Regex(
        """^(your|ur|the|a/?c|acct|account|card|bank|rs\.?|inr|upi|vpa|neft|imps|rtgs|you|xx\w*|\d+|.*\b(a/?c|acct|account)\b.*|(net ?banking|mobile ?banking|debit card|credit card).*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * @param sender SMS sender id (e.g. "VM-HDFCBK") or email From address, used to identify the bank.
     */
    fun parse(rawText: String, sender: String? = null): ParsedTransaction? {
        val text = rawText.replace(Regex("""\s+"""), " ").trim()
        if (text.isEmpty()) return null
        if (IGNORE_PATTERNS.any { it.containsMatchIn(text) }) return null

        val debitAt = DEBIT_WORDS.find(text)?.range?.first
        val creditAt = CREDIT_WORDS.find(text)?.range?.first
        val type = when {
            debitAt == null && creditAt == null -> return null
            creditAt == null -> TxnType.DEBIT
            debitAt == null -> TxnType.CREDIT
            debitAt <= creditAt -> TxnType.DEBIT
            else -> TxnType.CREDIT
        }

        val amount = findAmount(text) ?: return null
        if (amount <= 0) return null
        val isBillPayment = CARD_BILL.containsMatchIn(text)

        return ParsedTransaction(
            amountPaise = amount,
            type = type,
            merchant = findCounterparty(text, type),
            accountLast4 = (ACCOUNT.find(text) ?: ACCOUNT_FALLBACK.find(text))?.groupValues?.get(1)?.takeLast(4),
            accountKind = accountKind(text, type, isBillPayment),
            bank = Banks.detect(sender, text),
            mode = findMode(text),
            balancePaise = BALANCE.find(text)?.groupValues?.get(1)?.let(::toPaise),
            isCardBillPayment = isBillPayment,
            reference = REFERENCE.find(text)?.groupValues?.get(1)?.takeIf { it.any(Char::isDigit) },
        )
    }

    private fun accountKind(text: String, type: TxnType, isBillPayment: Boolean): AccountKind = when {
        // Bank account paying a card bill: the account is the bank, not the card.
        isBillPayment && type == TxnType.DEBIT -> AccountKind.BANK
        isBillPayment && type == TxnType.CREDIT -> AccountKind.CREDIT_CARD
        CREDIT_CARD.containsMatchIn(text) -> AccountKind.CREDIT_CARD
        else -> AccountKind.BANK
    }

    private fun findAmount(text: String): Long? {
        for (m in CURRENCY_AMOUNT.findAll(text)) {
            val before = text.substring(maxOf(0, m.range.first - 25), m.range.first)
            if (BALANCE_CONTEXT.containsMatchIn(before)) continue
            toPaise(m.groupValues[1])?.let { return it }
        }
        return VERB_AMOUNT.find(text)?.groupValues?.get(1)?.let(::toPaise)
    }

    private fun findCounterparty(text: String, type: TxnType): String? {
        UPI_PATH.find(text)?.groupValues?.get(1)?.let { clean(it) }?.let { return it }
        val patterns = if (type == TxnType.DEBIT) DEBIT_PAYEE else CREDIT_PAYER
        for (p in patterns) {
            for (m in p.findAll(text)) {
                clean(m.groupValues[1])?.let { return it }
            }
        }
        return VPA.find(text)?.groupValues?.get(1)
    }

    private fun clean(raw: String): String? {
        val s = raw.trim().trimEnd('.', '-', ',', ' ').replace(Regex("""^(vpa|mr\.?|ms\.?|mrs\.?)\s+""", RegexOption.IGNORE_CASE), "")
        if (s.length < 2) return null
        if (NOT_A_NAME.matches(s)) return null
        return s
    }

    private fun findMode(text: String): PaymentMode {
        val t = text.lowercase()
        return when {
            "upi" in t || "vpa" in t -> PaymentMode.UPI
            "atm" in t || "cash withdrawal" in t || "withdrawn" in t -> PaymentMode.ATM
            Regex("""\bimps\b""").containsMatchIn(t) -> PaymentMode.IMPS
            Regex("""\bneft\b""").containsMatchIn(t) -> PaymentMode.NEFT
            Regex("""\brtgs\b""").containsMatchIn(t) -> PaymentMode.RTGS
            "card" in t -> PaymentMode.CARD
            "net banking" in t || "netbanking" in t -> PaymentMode.NET_BANKING
            Regex("""\bche?que\b|\bchq\b""").containsMatchIn(t) -> PaymentMode.CHEQUE
            else -> PaymentMode.OTHER
        }
    }

    internal fun toPaise(s: String): Long? = try {
        BigDecimal(s.replace(",", "")).movePointRight(2).toLong()
    } catch (_: NumberFormatException) {
        null
    }

    /**
     * Heuristic for SMS senders. Indian banks send from DLT headers like "AD-HDFCBK" or "VM-ICICIT-S";
     * ordinary phone numbers are personal chats and are skipped.
     */
    fun isLikelyBankSender(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        val digits = address.count { it.isDigit() }
        if (digits >= 10 && address.all { it.isDigit() || it in "+ -()" }) return false
        return true
    }
}
