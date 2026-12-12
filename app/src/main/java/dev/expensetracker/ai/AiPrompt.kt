package dev.expensetracker.ai

import dev.expensetracker.data.AiVerdicts
import dev.expensetracker.data.Txn

/** What the model answered for one transaction. */
data class AiAnswer(
    /** One of [AiVerdicts]. */
    val verdict: String,
    /** A category from the list we gave, or null when none fits or it agrees with the current one. */
    val category: String?,
    val reason: String,
)

/**
 * Builds the prompt for the on-device model and reads its answer. Pure Kotlin, so it is unit tested.
 * The model only suggests; nothing here changes a transaction.
 */
object AiPrompt {
    /** Income, and any amount above this (paise), gets the "is it real?" check. ₹25,000. */
    const val BIG_AMOUNT_PAISE = 25_000_00L

    /** Email text sent to the model, cut so the prompt fits the model's ~4,000-token window. */
    const val MAX_EMAIL_CHARS = 2_500

    /** Whether a new transaction gets the automatic "is this a real payment?" check. */
    fun needsRealCheck(t: Txn): Boolean = t.isIncome || t.amountPaise > BIG_AMOUNT_PAISE

    /** Whether a new transaction gets an automatic category suggestion: only when the rules weren't sure. */
    fun needsCategoryCheck(t: Txn): Boolean = t.needsReview

    fun prompt(t: Txn, categories: List<String>, amountText: String): String = buildString {
        appendLine("You check transactions that an expense tracker app read from bank and card alert emails in India.")
        appendLine("The app read this email as a ${if (t.isIncome) "CREDIT (money received)" else "DEBIT (money spent)"} of $amountText.")
        appendLine("Payee: ${t.merchant.ifBlank { "unknown" }}. Current category: ${t.category}.")
        appendLine()
        appendLine("Questions:")
        appendLine("1. Did money actually move (REAL), or is the email only an offer, advertisement, loan or credit-limit pitch, cashback promise, reminder, notice or statement (OFFER)?")
        appendLine("2. Which one category fits best? Choose only from: ${categories.joinToString(", ")}.")
        appendLine()
        appendLine("Rules for question 1:")
        appendLine("- A bank, card or UPI alert saying an amount WAS credited, debited, received, sent, paid or transferred is REAL.")
        appendLine("- The other side is often a person, a UPI ID (like name@okaxis), a phone number or an unknown name. That is normal for transfers, repayments, refunds and payments between friends, and is NOT a sign of an offer.")
        appendLine("- An account or card number, a UPI or transaction reference, or an available balance are signs of a REAL alert.")
        appendLine("- OFFER only when the email itself is selling or promising something: words like pre-approved, eligible, apply now, get up to, limited period, or a payment that is only due, scheduled or proposed.")
        appendLine("- If you can't tell, answer UNSURE, not OFFER.")
        appendLine()
        appendLine("Answer in exactly three lines and nothing else:")
        appendLine("VERDICT: REAL or OFFER or UNSURE")
        appendLine("CATEGORY: <one category from the list>")
        appendLine("REASON: <one short sentence>")
        appendLine()
        appendLine("Email:")
        append(t.rawText.replace(Regex("\\s+"), " ").trim().take(MAX_EMAIL_CHARS))
    }

    private val moved = Regex(
        """(?i)\b(credited|debited|received|deposited|transferred|sent|paid|spent|withdrawn)\b""",
    )
    private val alertMark = Regex(
        """(?i)(\b(a/c|ac|acct|account|card)\b[^.]{0,30}?(x{2,}|\*{2,}|•{2,}|ending\s*(with\s*)?)\s*\d{3,4}""" +
            """|\b(upi|utr|imps|neft|rtgs|txn|transaction)\b[^.]{0,30}?\b(ref(erence)?|no|number|id)\b[^.]{0,6}?\d{6,}""" +
            """|\bref(erence)?\s*(no\.?|number)?\s*[:#]?\s*\d{8,}""" +
            """|\bavl\.?\s*bal|\bavailable balance)""",
    )
    private val pitch = Regex(
        """(?i)\b(pre-?approved|eligible|apply now|get up to|limited period|offer valid|you could|you can (get|avail)|""" +
            """loan of|credit limit (has been )?(increased|enhanced)|will be (credited|debited)|is due|due date|scheduled)\b""",
    )

    /**
     * Whether the email reads like a bank, card or UPI alert for money that already moved: a "credited /
     * debited / sent" word plus an account mask, a transaction reference or a balance, and no sales
     * language. A person or a UPI ID on the other side doesn't matter. The model may not call these an offer.
     */
    fun looksLikeCompletedAlert(raw: String): Boolean {
        val text = raw.replace(Regex("\\s+"), " ")
        return moved.containsMatchIn(text) && alertMark.containsMatchIn(text) && !pitch.containsMatchIn(text)
    }

    /** [parse], then overrules an OFFER verdict on a clear completed-payment alert, which the small model sometimes gets wrong. */
    fun answerFor(t: Txn, text: String, categories: List<String>): AiAnswer {
        val a = parse(text, categories, t.category)
        return if (a.verdict == AiVerdicts.OFFER && looksLikeCompletedAlert(t.rawText)) {
            a.copy(verdict = AiVerdicts.REAL, reason = "A bank alert for money that already moved.")
        } else {
            a
        }
    }

    /** Reads the model's three lines. Tolerates markdown, extra text and odd casing. */
    fun parse(text: String, categories: List<String>, current: String): AiAnswer {
        fun field(name: String): String? = Regex("""(?im)^[\s*#>-]*$name\s*[:：]\s*\**\s*(.+)$""")
            .find(text)?.groupValues?.get(1)?.trim()?.trim('*', '"', '.', ' ')
        val v = field("VERDICT")?.uppercase().orEmpty()
        val verdict = when {
            v.startsWith("OFFER") || v.startsWith("NOT") -> AiVerdicts.OFFER
            v.startsWith("REAL") -> AiVerdicts.REAL
            else -> AiVerdicts.UNSURE
        }
        val said = field("CATEGORY").orEmpty()
        val category = categories.firstOrNull { it.equals(said, ignoreCase = true) }
            ?: categories.filter { said.contains(it, ignoreCase = true) }.maxByOrNull { it.length }
        val reason = field("REASON").orEmpty().take(200)
        return AiAnswer(
            verdict = verdict,
            category = category?.takeIf { it != current },
            reason = reason.ifBlank { if (verdict == AiVerdicts.OFFER) "Looks like an offer, not a real payment." else "" },
        )
    }
}
