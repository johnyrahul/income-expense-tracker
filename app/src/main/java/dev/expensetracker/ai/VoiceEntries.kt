package dev.expensetracker.ai

/** One cash spend heard by voice, for the user to check before saving. */
data class VoiceEntry(val amountPaise: Long, val category: String, val note: String)

/**
 * Splits what the user said ("200 for vegetables and 50 auto") into entries. The on-device model
 * does the splitting; the app reads its lines and checks every amount against the spoken text.
 * Nothing is saved here: the user edits and taps Save.
 */
object VoiceEntries {
    fun prompt(spoken: String, categories: List<String>): String = buildString {
        appendLine("Split this spoken note about cash spending into separate expenses.")
        appendLine("Write one line per expense, in this exact format, and nothing else:")
        appendLine("AMOUNT | CATEGORY | WHAT")
        appendLine("AMOUNT is the number of rupees as digits only. CATEGORY is one of: ${categories.joinToString(", ")}.")
        appendLine("WHAT is a few words on what it was for.")
        appendLine()
        append("Spoken note: ").append(spoken.trim().take(500))
    }

    /** Reads the model's lines. Amounts that aren't in what was said are dropped (never invented). */
    fun parse(text: String, spoken: String, categories: List<String>): List<VoiceEntry> {
        val said = spokenAmounts(spoken)
        return text.lines().mapNotNull { line ->
            val parts = line.trim().trim('-', '*', ' ').split('|').map { it.trim() }
            if (parts.size < 2) return@mapNotNull null
            val paise = rupeesToPaise(parts[0]) ?: return@mapNotNull null
            if (said.isNotEmpty() && paise !in said) return@mapNotNull null
            val category = categories.firstOrNull { it.equals(parts[1], true) }
                ?: categories.firstOrNull { parts[1].contains(it, true) } ?: "Other"
            VoiceEntry(paise, category, parts.getOrElse(2) { "" }.take(60))
        }
    }

    /** Without the model: one entry per amount heard, with the words after it as the note. */
    fun fallback(spoken: String): List<VoiceEntry> =
        Regex("""(?:₹|rs\.?\s*|rupees\s*)?(\d[\d,]*(?:\.\d{1,2})?)\s*(?:rupees|rs\.?|₹)?\s*([^\d]*)""", RegexOption.IGNORE_CASE)
            .findAll(spoken).mapNotNull { m ->
                val paise = rupeesToPaise(m.groupValues[1]) ?: return@mapNotNull null
                val note = m.groupValues[2].replace(Regex("""(?i)^\s*(for|on|to)\s+"""), "")
                    .replace(Regex("""(?i)\s+(and|,)\s*$"""), "").trim().take(60)
                VoiceEntry(paise, "Other", note)
            }.toList()

    private fun spokenAmounts(spoken: String): Set<Long> =
        Regex("""\d[\d,]*(?:\.\d{1,2})?""").findAll(spoken).mapNotNull { rupeesToPaise(it.value) }.toSet()

    fun rupeesToPaise(s: String): Long? {
        val n = Regex("""\d[\d,]*(?:\.\d{1,2})?""").find(s)?.value?.replace(",", "") ?: return null
        val v = n.toBigDecimalOrNull() ?: return null
        if (v.signum() <= 0) return null
        return v.movePointRight(2).toLong()
    }
}
