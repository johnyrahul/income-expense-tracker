package dev.expensetracker.ai

import dev.expensetracker.parser.Bucket
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** What kind of money a question is about. */
enum class MoneyKind(val word: String) { SPENT("spent"), INCOME("income"), INVESTED("invested") }

/** What the answer should be. */
enum class MoneyAnswer { TOTAL, AVERAGE, TOP_PAYEES, TOP_CATEGORIES, COUNT, LARGEST }

/**
 * A question in plain words, turned into a filter by the on-device model. Only the filter comes
 * from the model: every number is computed by the app from the user's own transactions.
 */
data class MoneyQuery(
    val kind: MoneyKind,
    /** First and last month, both included. */
    val from: YearMonth,
    val to: YearMonth,
    val category: String? = null,
    val payee: String? = null,
    val answer: MoneyAnswer = MoneyAnswer.TOTAL,
) {
    val months: Int get() = (to.year - from.year) * 12 + (to.monthValue - from.monthValue) + 1
}

/** One transaction, as the question engine sees it. */
data class MoneyRow(
    val id: Long,
    val amountPaise: Long,
    val timestamp: Long,
    val category: String,
    val merchant: String,
    val bucket: Bucket?,
)

/** The computed answer. [ids] are the matching transactions, newest first. */
data class MoneyResult(
    val query: MoneyQuery,
    val totalPaise: Long,
    val count: Int,
    val ids: List<Long>,
    /** Top payees / categories / largest payments: label and amount. */
    val lines: List<Pair<String, Long>> = emptyList(),
    /** The plain sentence the app writes itself (the model may reword it, keeping the numbers). */
    val sentence: String,
)

object MoneyQuestion {
    val EXAMPLES = listOf(
        "How much did I spend on food last month?",
        "What did I spend at Swiggy this year?",
        "Top 5 payees in the last 3 months",
        "Average monthly spend on fuel since August",
        "How much was invested this month?",
    )

    fun prompt(question: String, today: YearMonth, categories: List<String>): String = buildString {
        appendLine("Turn a question about personal finances into a search filter for an expense tracker app.")
        appendLine("The current month is $today. Do NOT answer the question and do NOT calculate anything.")
        appendLine("Reply with only a JSON object with these keys:")
        appendLine("""{"kind": "SPENT" or "INCOME" or "INVESTED",""")
        appendLine(""" "period": "THIS_MONTH" or "LAST_MONTH" or "LAST_3_MONTHS" or "LAST_6_MONTHS" or "LAST_12_MONTHS" or "THIS_YEAR" or "YYYY-MM" or "YYYY-MM to YYYY-MM",""")
        appendLine(""" "category": one of [${categories.joinToString(", ")}] or "NONE",""")
        appendLine(""" "payee": the shop, person or company named in the question, or "NONE",""")
        appendLine(""" "answer": "TOTAL" or "AVERAGE" or "TOP_PAYEES" or "TOP_CATEGORIES" or "COUNT" or "LARGEST"}""")
        appendLine("If the question is not about the user's money, reply with {\"kind\": \"NONE\"}.")
        appendLine()
        append("Question: ").append(question.trim().take(300))
    }

    /** Reads the model's filter (JSON, or key: value lines). Null when it isn't a money question. */
    fun parse(text: String, today: YearMonth, categories: List<String>): MoneyQuery? {
        fun field(key: String): String? = Regex("""(?i)"?$key"?\s*[:=]\s*"?([^"\n,}]*(?:\sto\s[^"\n,}]*)?)"?""")
            .find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() && !it.equals("NONE", true) && !it.equals("null", true) }
        val kind = when (field("kind")?.uppercase()?.take(3)) {
            "SPE", "EXP" -> MoneyKind.SPENT
            "INC", "EAR" -> MoneyKind.INCOME
            "INV" -> MoneyKind.INVESTED
            else -> return null
        }
        val (from, to) = period(field("period"), today)
        val said = field("category")
        val category = said?.let { s -> categories.firstOrNull { it.equals(s, true) } ?: categories.firstOrNull { s.contains(it, true) || it.contains(s, true) } }
        val answer = field("answer")?.uppercase()?.let { a -> MoneyAnswer.entries.firstOrNull { a.startsWith(it.name) || a.contains(it.name) } }
            ?: MoneyAnswer.TOTAL
        return MoneyQuery(kind, from, to, category, field("payee")?.take(60), answer)
    }

    /** First and last month of a period word; anything unreadable means this month. Never past [today]. */
    fun period(p: String?, today: YearMonth): Pair<YearMonth, YearMonth> {
        val s = p?.trim()?.uppercase().orEmpty()
        val months = Regex("""\d{4}-\d{2}""").findAll(s).mapNotNull { runCatching { YearMonth.parse(it.value) }.getOrNull() }.toList()
        val n = Regex("""LAST_?(\d+)_?MONTHS?""").find(s)?.groupValues?.get(1)?.toLongOrNull()
        val range = when {
            months.size >= 2 -> minOf(months[0], months[1]) to maxOf(months[0], months[1])
            months.size == 1 -> months[0] to months[0]
            s.startsWith("LAST_MONTH") || s == "PREVIOUS_MONTH" -> today.minusMonths(1) to today.minusMonths(1)
            n != null -> today.minusMonths(n.coerceIn(1, 60) - 1) to today
            s.startsWith("THIS_YEAR") -> YearMonth.of(today.year, 1) to today
            s.startsWith("LAST_YEAR") -> YearMonth.of(today.year - 1, 1) to YearMonth.of(today.year - 1, 12)
            else -> today to today
        }
        return minOf(range.first, today) to minOf(range.second, today)
    }

    /** Works out the answer from the user's transactions. All arithmetic is here, never in the model. */
    fun answer(q: MoneyQuery, rows: List<MoneyRow>, zone: ZoneId = ZoneId.systemDefault()): MoneyResult {
        fun monthOf(r: MoneyRow) = YearMonth.from(Instant.ofEpochMilli(r.timestamp).atZone(zone))
        val buckets = when (q.kind) {
            MoneyKind.SPENT -> setOf(Bucket.SPENT, Bucket.REFUND)
            MoneyKind.INCOME -> setOf(Bucket.INCOME)
            MoneyKind.INVESTED -> setOf(Bucket.INVESTED)
        }
        val words = q.payee?.lowercase()?.split(Regex("\\W+"))?.filter { it.length >= 2 }.orEmpty()
        val match = rows.filter { r ->
            r.bucket in buckets && monthOf(r) in q.from..q.to &&
                (q.category == null || r.category.equals(q.category, true)) &&
                (words.isEmpty() || words.all { r.merchant.lowercase().contains(it) })
        }.sortedByDescending { it.timestamp }
        // Refunds reduce spending.
        fun signed(r: MoneyRow) = if (r.bucket == Bucket.REFUND) -r.amountPaise else r.amountPaise
        val total = match.sumOf { signed(it) }
        val paid = match.filter { it.bucket != Bucket.REFUND }
        val lines = when (q.answer) {
            MoneyAnswer.TOP_PAYEES -> paid.groupBy { it.merchant.ifBlank { "Unknown payee" } }
                .map { (k, v) -> k to v.sumOf { it.amountPaise } }.sortedByDescending { it.second }.take(5)
            MoneyAnswer.TOP_CATEGORIES -> paid.groupBy { it.category }
                .map { (k, v) -> k to v.sumOf { it.amountPaise } }.sortedByDescending { it.second }.take(5)
            MoneyAnswer.LARGEST -> paid.sortedByDescending { it.amountPaise }.take(5).map { it.merchant.ifBlank { it.category } to it.amountPaise }
            else -> emptyList()
        }
        return MoneyResult(q, total, match.size, match.map { it.id }, lines, sentence(q, total, match.size, lines))
    }

    private fun sentence(q: MoneyQuery, total: Long, count: Int, lines: List<Pair<String, Long>>): String {
        val what = listOfNotNull(q.category?.let { "on $it" }, q.payee?.let { "at $it" }).joinToString(" ")
        val verb = when (q.kind) {
            MoneyKind.SPENT -> "You spent"
            MoneyKind.INCOME -> "You received"
            MoneyKind.INVESTED -> "You invested"
        }
        val period = periodText(q)
        if (count == 0) return "No ${q.kind.word} transactions${if (what.isEmpty()) "" else " $what"} $period."
        return when (q.answer) {
            MoneyAnswer.AVERAGE -> "$verb ${rupees(total / q.months)} a month on average${if (what.isEmpty()) "" else " $what"} $period (${rupees(total)} over ${q.months} months)."
            MoneyAnswer.COUNT -> "$count ${q.kind.word} transactions${if (what.isEmpty()) "" else " $what"} $period, ${rupees(total)} in all."
            MoneyAnswer.TOP_PAYEES, MoneyAnswer.TOP_CATEGORIES, MoneyAnswer.LARGEST ->
                "${if (q.answer == MoneyAnswer.LARGEST) "Largest" else "Top"}${if (what.isEmpty()) "" else " $what"} $period: " +
                    lines.first().let { "${it.first} with ${rupees(it.second)}" } + " (${rupees(total)} in all)."
            MoneyAnswer.TOTAL -> "$verb ${rupees(total)}${if (what.isEmpty()) "" else " $what"} $period, in $count transactions."
        }
    }

    fun periodText(q: MoneyQuery): String {
        val f = java.time.format.DateTimeFormatter.ofPattern("MMM yyyy")
        return if (q.from == q.to) "in ${q.from.format(f)}" else "from ${q.from.format(f)} to ${q.to.format(f)}"
    }

    /** "₹1,23,456" (Indian grouping, whole rupees). */
    fun rupees(paise: Long): String {
        val r = Math.round(paise / 100.0)
        val s = kotlin.math.abs(r).toString()
        val grouped = if (s.length <= 3) s else {
            val head = s.dropLast(3)
            head.reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
        }
        return (if (r < 0) "−₹" else "₹") + grouped
    }

    /** The model's rewording, only if every ₹ amount in it is one the app computed. Otherwise the app's sentence. */
    fun checkedSentence(model: String?, result: MoneyResult): String {
        val text = model?.lines()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.removePrefix("Answer:")?.trim()
            ?: return result.sentence
        val allowed = Regex("""₹[\d,]+""").findAll(result.sentence + " " + result.lines.joinToString { rupees(it.second) })
            .map { it.value.trimEnd(',') }.toSet()
        val used = Regex("""(?:₹|Rs\.?\s?|INR\s?)[\d,]+""").findAll(text).map { it.value.trimEnd(',') }.toList()
        val ok = used.isNotEmpty() && used.all { it in allowed } && text.length <= 300
        return if (ok) text else result.sentence
    }

    fun rewordPrompt(question: String, result: MoneyResult): String = buildString {
        appendLine("Rewrite this answer as one short, friendly sentence that answers the question.")
        appendLine("Use exactly the same ₹ amounts and numbers. Do not add or change any number.")
        appendLine("Question: ${question.trim().take(300)}")
        append("Answer: ${result.sentence}")
    }
}
