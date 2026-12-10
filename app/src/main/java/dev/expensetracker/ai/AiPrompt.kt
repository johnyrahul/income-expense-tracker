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
        appendLine("1. Is this a real completed payment, or is the email only an offer, advertisement, loan or credit-limit pitch, cashback promise, reminder, notice or statement (no money actually moved)?")
        appendLine("2. Which one category fits best? Choose only from: ${categories.joinToString(", ")}.")
        appendLine()
        appendLine("Answer in exactly three lines and nothing else:")
        appendLine("VERDICT: REAL or OFFER or UNSURE")
        appendLine("CATEGORY: <one category from the list>")
        appendLine("REASON: <one short sentence>")
        appendLine()
        appendLine("Email:")
        append(t.rawText.replace(Regex("\\s+"), " ").trim().take(MAX_EMAIL_CHARS))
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
