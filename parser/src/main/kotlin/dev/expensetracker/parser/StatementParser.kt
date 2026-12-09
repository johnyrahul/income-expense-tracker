package dev.expensetracker.parser

import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** A credit card statement ("your bill is generated"): what is owed and by when. Never a transaction. */
data class ParsedStatement(
    val bank: String?,
    /** Last digits of the card, when the email names them (Scapia's don't). */
    val cardLast4: String?,
    /** Total amount due; null when the email doesn't say (the amount is only in the PDF). */
    val totalDuePaise: Long?,
    val dueDate: LocalDate?,
    /** The statement date, when the email gives it; otherwise the email's date is used. */
    val statementDate: LocalDate?,
)

/**
 * Reads credit card statement emails from their text (subject + body). Password-protected PDF
 * statements aren't opened: when the body has no amount, the statement is still recorded, with
 * the amount unknown, so the user can enter it.
 */
object StatementParser {
    private const val NUM = """(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)"""

    /** "statement", "bill generated", "e-statement": the email is about a card statement. */
    private val STATEMENT_WORDS = Regex(
        """\b(?:e-?)?statement\b|\bbill\b.{0,60}\b(?:generated|is ready|is out|is here|is due)\b|\b(?:generated|is ready)\b.{0,40}\bbill\b|\bbill summary\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CARD_WORDS = Regex("""\bcredit\s*card\b|\bcard\b""", RegexOption.IGNORE_CASE)
    /** Savings account and mutual fund statements, and other emails that only mention a statement. */
    private val NOT_A_CARD_STATEMENT = Regex(
        """\b(?:savings|current|salary)\s+(?:a/?c|account)\b.{0,40}\bstatement\b|\baccount statement\b|\bconsolidated account statement\b|\bmutual fund\b|\bfolio\b|\bdemat\b|\bloan account\b|\binterest certificate\b|\btax\b.{0,20}\bstatement\b|\bnsdl\b|\bcdsl\b|\breward\s+points?\s+(?:e-?)?statement\b|\bpoints\s+worth\b|""" +
            // Newsletters (CRED "the fine print, explained": "you spend ₹45,000 on a card ... your statement").
            """\bthe fine print,? explained\b|\bcredit utili[sz]ation ratio (?:decoded|means)\b|\blet.s get into the fine print\b""",
        RegexOption.IGNORE_CASE,
    )
    /** A payment confirmation or a card spend alert that happens to say "statement" in its footer. */
    private val PAYMENT_OR_SPEND = Regex(
        """\b(?:payment (?:of .{0,30})?(?:has been )?received|thank you for (?:your |the )?payment|has been debited|was spent|is debited|spent on)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val TOTAL_DUE = listOf(
        Regex("""\btotal\s+(?:amount\s+)?(?:payment\s+)?due\s*(?:amount)?\s*(?:is|of|:|-|=)?\s*(?:rs\.?|inr|₹)\s*:?\s*(-?)$NUM""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:total\s+)?(?:outstanding|statement)\s+(?:amount|balance)\s*(?:is|of|:|-)?\s*(?:rs\.?|inr|₹)\s*:?\s*(-?)$NUM""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:bill|due)\s+amount\s*(?:is|of|:|-)?\s*(?:rs\.?|inr|₹)\s*:?\s*(-?)$NUM""", RegexOption.IGNORE_CASE),
        Regex("""\bamount\s+(?:due|payable)\s*(?:is|of|:|-)?\s*(?:rs\.?|inr|₹)\s*:?\s*(-?)$NUM""", RegexOption.IGNORE_CASE),
        // "Total Amount Due: 12,345.00" without a currency sign.
        Regex("""\btotal\s+(?:amount\s+)?due\s*(?:is|:|-)\s*(-?)$NUM\b""", RegexOption.IGNORE_CASE),
        // "₹12,345.00 is due" / "bill of ₹12,345 is generated".
        Regex("""(?:rs\.?|inr|₹)\s*(-?)$NUM\s+(?:is\s+)?due\b""", RegexOption.IGNORE_CASE),
        Regex("""\bbill\s+of\s+(?:rs\.?|inr|₹)\s*(-?)$NUM""", RegexOption.IGNORE_CASE),
    )

    private const val MONTHS = """jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"""
    /** 05-01-2027, 05/01/27, 2027-01-05, 5 Jan 2027, 5th January, Jan 5, 2027. */
    private const val DATE = """(\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4}|\d{4}-\d{2}-\d{2}|\d{1,2}(?:st|nd|rd|th)?[\s\-]+(?:$MONTHS)[,\s\-]*(?:\d{2,4})?|(?:$MONTHS)\s+\d{1,2}(?:st|nd|rd|th)?,?\s*(?:\d{4})?)"""
    private val DUE_DATE = listOf(
        Regex("""\b(?:payment\s+)?due\s+(?:date|by|on)\s*(?:is|:|-)?\s*$DATE""", RegexOption.IGNORE_CASE),
        Regex("""\bpay\s+(?:by|before|on or before)\s*:?\s*$DATE""", RegexOption.IGNORE_CASE),
        Regex("""\bdue\s*:?\s*$DATE""", RegexOption.IGNORE_CASE),
    )
    /** "Statement date: 8 Dec", "bill generated on Jun 24, 2026" (CRED). */
    private val STATEMENT_DATE = Regex("""\b(?:statement|bill)\s+(?:date|generated on|dated)\s*(?:is|:|-)?\s*$DATE""", RegexOption.IGNORE_CASE)
    private val PERIOD_END = Regex("""\b(?:statement\s+)?(?:for the\s+)?period\b.{0,40}?\bto\s*$DATE""", RegexOption.IGNORE_CASE)

    private val CARD_LAST4 = listOf(
        Regex("""(?<!\d)\d{4}\s*[xX*]{4}\s*[xX*]{4}\s*(\d{4})(?!\d)"""),
        Regex("""\bcard\b.{0,40}?\b(?:ending|ending with|ending in|no\.?|number)\s*:?\s*(?:[xX*]+\s*)?(\d{4})(?!\d)""", RegexOption.IGNORE_CASE),
        // "XX1234", "XXXX-3007", "•••• 1537" (CRED), "xxxx-3007" (Kiwi).
        Regex("""(?<![A-Za-z0-9])[xX*•●]{2,}\s?-?\s?(\d{4})(?!\d)"""),
    )

    /** Reward points, savings account and other statements that aren't a card bill. */
    fun isNotACardBill(text: String): Boolean =
        NOT_A_CARD_STATEMENT.containsMatchIn(TransactionParser.stripBoilerplate(text)) ||
            // CRED's payment confirmation repeats the bill ("latest statement ... bill amount"): it's a payment.
            CardPaymentConfirmations.parse(text) != null

    fun parse(text: String, sender: String?, received: LocalDate): ParsedStatement? {
        val clean = TransactionParser.stripBoilerplate(text)
        if (!STATEMENT_WORDS.containsMatchIn(clean)) return null
        if (CardPaymentConfirmations.parse(text) != null) return null
        // A transaction alert whose footer mentions the statement ("…in your next statement").
        if (TransactionParser.parse(text, sender) != null) return null
        if (!CARD_WORDS.containsMatchIn(clean) && !isCardIssuerSender(sender)) return null
        if (NOT_A_CARD_STATEMENT.containsMatchIn(clean)) return null
        if (PAYMENT_OR_SPEND.containsMatchIn(clean) && TOTAL_DUE.none { it.containsMatchIn(clean) }) return null
        val total = TOTAL_DUE.firstNotNullOfOrNull { r ->
            r.find(clean)?.let { m ->
                val paise = toPaise(m.groupValues[2]) ?: return@let null
                if (m.groupValues[1] == "-") -paise else paise
            }
        }
        val statementDate = STATEMENT_DATE.find(clean)?.let { parseDate(it.groupValues[1], received) }
            ?: PERIOD_END.find(clean)?.let { parseDate(it.groupValues[1], received) }
        val dueDate = DUE_DATE.firstNotNullOfOrNull { r -> r.find(clean)?.let { parseDate(it.groupValues[1], received, future = true) } }
        val last4 = CARD_LAST4.firstNotNullOfOrNull { it.find(clean)?.groupValues?.get(1) }
        // An email that says "statement" but gives neither an amount nor a due date and doesn't
        // say a bill is ready is not one we can use (e.g. "update your statement address").
        if (total == null && dueDate == null && !Regex("""\b(?:generated|is ready|is out|attached|e-?statement)\b""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) {
            return null
        }
        return ParsedStatement(
            bank = cardBank(sender, clean) ?: if (sender.orEmpty().contains("scapia", ignoreCase = true)) "Federal" else null,
            cardLast4 = last4,
            totalDuePaise = total,
            dueDate = dueDate,
            statementDate = statementDate,
        )
    }

    /**
     * The card's bank: the sender's, else the bank named just before the first "card", else any
     * bank in the text. Bill-payment apps (CRED, Kiwi) send these too, with other banks' offers in
     * the same email, so the first bank anywhere in the text can be the wrong one.
     */
    private fun cardBank(sender: String?, text: String): String? {
        if (!sender.isNullOrBlank()) Banks.detect(sender, "")?.let { return it }
        for (m in Regex("""\bcard\b""", RegexOption.IGNORE_CASE).findAll(text)) {
            val before = text.substring(maxOf(0, m.range.first - 40), m.range.first)
            Banks.detect(null, before)?.let { return it }
        }
        return Banks.detect(null, text)
    }

    private fun isCardIssuerSender(sender: String?): Boolean =
        Regex("""cards?|credit|scapia|onecard|sbicard""", RegexOption.IGNORE_CASE).containsMatchIn(sender.orEmpty())

    private fun toPaise(num: String): Long? =
        num.replace(",", "").toBigDecimalOrNull()?.movePointRight(2)?.toLong()

    /** Parses [s]; a date without a year is the next one on or after [near] when [future], else the last one. */
    internal fun parseDate(s: String, near: LocalDate, future: Boolean = false): LocalDate? {
        val t = s.trim().lowercase().replace(Regex("""(\d)(st|nd|rd|th)\b"""), "$1")
        Regex("""^(\d{4})-(\d{2})-(\d{2})$""").find(t)?.let { m ->
            return runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
        }
        Regex("""^(\d{1,2})[-/.](\d{1,2})[-/.](\d{2,4})$""").find(t)?.let { m ->
            val y = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
            return runCatching { LocalDate.of(y, m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()
        }
        val day = Regex("""\d{1,2}""").find(t)?.value?.toInt() ?: return null
        val month = monthOf(t) ?: return null
        // "5 jan 2027", "jan 5, 2027", or "05-jan-27" (two digits only after day and month).
        val year = Regex("""\b(\d{4})\b""").find(t)?.value?.toInt()
            ?: Regex("""^\d{1,2}[\s\-]+[a-z]+[\s,\-]+(\d{2})$""").find(t)?.groupValues?.get(1)?.toInt()?.plus(2000)
        if (year != null) return runCatching { LocalDate.of(year, month, day) }.getOrNull()
        val sameYear = runCatching { LocalDate.of(near.year, month, day) }.getOrNull() ?: return null
        return when {
            future && sameYear.isBefore(near.minusDays(15)) -> sameYear.plusYears(1)
            !future && sameYear.isAfter(near.plusDays(1)) -> sameYear.minusYears(1)
            else -> sameYear
        }
    }

    private fun monthOf(t: String): Month? = Month.entries.firstOrNull { m ->
        val name = m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase()
        Regex("""\b${name.take(3)}""").containsMatchIn(t)
    }
}

/** A bill's state, from the payments made after its statement. */
enum class BillStatus { PAID, PARTLY_PAID, UNPAID, OVERDUE, NOTHING_DUE, AMOUNT_UNKNOWN }

object CardBills {
    /**
     * [paidPaise]: payments made towards the card since the statement. A bill the user marked paid
     * is paid whatever the payments say.
     */
    fun status(totalDuePaise: Long?, paidPaise: Long, dueDate: LocalDate?, today: LocalDate, userPaid: Boolean): BillStatus = when {
        userPaid -> BillStatus.PAID
        totalDuePaise == null -> if (paidPaise > 0) BillStatus.PAID else BillStatus.AMOUNT_UNKNOWN
        totalDuePaise <= 0 -> BillStatus.NOTHING_DUE
        paidPaise >= totalDuePaise - 100 -> BillStatus.PAID // within ₹1 (rounding)
        dueDate != null && today.isAfter(dueDate) -> BillStatus.OVERDUE
        paidPaise > 0 -> BillStatus.PARTLY_PAID
        else -> BillStatus.UNPAID
    }
}

/** A statement, for matching payments to it. [cardId] is the card's account, when known. */
data class BillStatement(
    val id: Long,
    val cardId: Long?,
    val statementDate: LocalDate,
    val dueDate: LocalDate?,
    val totalDuePaise: Long?,
)

/**
 * A card bill payment. [cardId] is set for the card's own "payment received" credit; a bank debit
 * paying a card (often through CRED, which doesn't say which card) has none.
 */
data class BillPayment(val id: Long, val amountPaise: Long, val date: LocalDate, val cardId: Long?)

object BillMatcher {
    /**
     * Which payments paid which statement (statement id → payment ids).
     * - A card's own payment-received credits count towards that card's statement whose period
     *   they fall in: from its statement date until the next statement.
     * - When a statement has none, a bank debit paying a card bill is used: one of the same amount
     *   (within ₹1) between the statement date and a few days after the due date.
     */
    fun match(statements: List<BillStatement>, payments: List<BillPayment>): Map<Long, List<Long>> {
        val result = HashMap<Long, MutableList<Long>>()
        val byCard = statements.filter { it.cardId != null }.groupBy { it.cardId }
            .mapValues { (_, list) -> list.sortedBy { it.statementDate } }
        for (p in payments.filter { it.cardId != null }) {
            val list = byCard[p.cardId] ?: continue
            val s = list.lastOrNull { !p.date.isBefore(it.statementDate) } ?: continue
            result.getOrPut(s.id) { mutableListOf() } += p.id
        }
        val used = HashSet<Long>()
        val debits = payments.filter { it.cardId == null }
        for (s in statements.sortedBy { it.dueDate ?: it.statementDate }) {
            if (result.containsKey(s.id)) continue
            val total = s.totalDuePaise ?: continue
            if (total <= 0) continue
            val last = (s.dueDate ?: s.statementDate.plusDays(30)).plusDays(5)
            val pick = debits.filter { d ->
                d.id !in used && !d.date.isBefore(s.statementDate) && !d.date.isAfter(last) &&
                    kotlin.math.abs(d.amountPaise - total) <= 100
            }.minByOrNull { it.date }
            if (pick != null) {
                used += pick.id
                result[s.id] = mutableListOf(pick.id)
            }
        }
        return result
    }
}
