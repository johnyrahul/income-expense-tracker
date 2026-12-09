package dev.expensetracker.parser

/**
 * The keyword rules in rules.txt (next to this class): categories' keywords, banks' names, junk
 * phrases and which Gmail emails to read. Loaded once; see the file's header for its format.
 */
object Rules {
    /** A named keyword list, e.g. category "Groceries" and its keywords, in file order. */
    data class Named(val name: String, val keywords: List<String>)

    private val sections: List<Pair<String, List<String>>> by lazy { parse(load()) }

    val expense: List<Named> by lazy { named("expense") }
    val income: List<Named> by lazy { named("income") }
    val banks: List<Named> by lazy { named("bank") }
    val upiAppSenders: List<String> by lazy { keywords("upi-app-senders") }
    val ignore: List<Regex> by lazy { lines("ignore").map { Regex(it, RegexOption.IGNORE_CASE) } }
    val gmailSubjectWords: List<String> by lazy { keywords("gmail-subject-words") }
    val gmailSenderParts: List<String> by lazy { keywords("gmail-sender-parts") }
    val platformSenders: List<String> by lazy { keywords("platform-senders") }

    private fun load(): String =
        requireNotNull(Rules::class.java.getResourceAsStream("rules.txt")) { "rules.txt is missing" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** Sections in file order: header ("expense: Groceries") and its non-comment lines. */
    internal fun parse(text: String): List<Pair<String, List<String>>> {
        val out = mutableListOf<Pair<String, MutableList<String>>>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                out += line.substring(1, line.length - 1).trim() to mutableListOf()
            } else {
                check(out.isNotEmpty()) { "rules.txt: '$line' is outside a section" }
                out.last().second += line
            }
        }
        return out
    }

    private fun splitKeywords(lines: List<String>) = lines.flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }

    private fun lines(kind: String) = sections.filter { it.first == kind }.flatMap { it.second }

    private fun keywords(kind: String) = splitKeywords(lines(kind))

    private fun named(kind: String): List<Named> = sections
        .filter { it.first.substringBefore(':').trim() == kind && ':' in it.first }
        .map { (header, body) -> Named(header.substringAfter(':').trim(), splitKeywords(body)) }
}
