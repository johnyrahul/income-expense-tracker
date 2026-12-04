package dev.expensetracker.parser

import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** One transaction as it appears in the export file. Amounts in paise; time as local date-time. */
data class CsvRecord(
    val dateTime: LocalDateTime,
    val type: TxnType,
    val amountPaise: Long,
    val category: String,
    val merchant: String,
    val accountName: String,
    val accountKind: String,
    val bank: String,
    val accountLast4: String,
    val mode: String,
    val source: String,
    val needsReview: Boolean,
    val note: String,
    val reference: String,
    val sourceKey: String,
    val rawText: String,
)

/**
 * Reads and writes the CSV backup format (RFC 4180 quoting, UTF-8, header row).
 * Opens in Excel / Google Sheets, and imports back into the app on another phone.
 */
object CsvCodec {
    val HEADER = listOf(
        "date", "type", "amount", "category", "merchant", "account", "account_kind", "bank",
        "account_last4", "mode", "source", "needs_review", "note", "reference", "source_key", "raw_text",
    )
    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun write(records: List<CsvRecord>, out: Appendable) {
        out.append(HEADER.joinToString(",")).append("\r\n")
        for (r in records) {
            val cells = listOf(
                r.dateTime.format(DATE_FMT),
                if (r.type == TxnType.DEBIT) "EXPENSE" else "INCOME",
                BigDecimal.valueOf(r.amountPaise, 2).toPlainString(),
                r.category, r.merchant, r.accountName, r.accountKind, r.bank, r.accountLast4, r.mode,
                r.source, if (r.needsReview) "yes" else "no", r.note, r.reference, r.sourceKey, r.rawText,
            )
            out.append(cells.joinToString(",") { quote(it) }).append("\r\n")
        }
    }

    class ParseResult(val records: List<CsvRecord>, val errors: List<String>)

    fun read(text: String): ParseResult {
        val rows = splitRows(text.removePrefix("﻿"))
        if (rows.isEmpty()) return ParseResult(emptyList(), listOf("File is empty"))
        val header = rows.first().map { it.trim().lowercase() }
        val idx = HEADER.associateWith { header.indexOf(it) }
        val required = listOf("date", "type", "amount")
        val missing = required.filter { idx[it] == -1 }
        if (missing.isNotEmpty()) return ParseResult(emptyList(), listOf("Missing columns: ${missing.joinToString()}"))

        val records = mutableListOf<CsvRecord>()
        val errors = mutableListOf<String>()
        rows.drop(1).forEachIndexed { i, row ->
            if (row.all { it.isBlank() }) return@forEachIndexed
            fun col(name: String): String = idx[name]?.takeIf { it >= 0 }?.let { row.getOrNull(it) }?.trim().orEmpty()
            try {
                val type = when (col("type").uppercase()) {
                    "EXPENSE", "DEBIT" -> TxnType.DEBIT
                    "INCOME", "CREDIT" -> TxnType.CREDIT
                    else -> error("unknown type '${col("type")}'")
                }
                val amount = BigDecimal(col("amount").replace(",", "")).movePointRight(2).toLong()
                records += CsvRecord(
                    dateTime = parseDate(col("date")),
                    type = type,
                    amountPaise = amount,
                    category = col("category").ifEmpty { Categorizer.OTHER },
                    merchant = col("merchant"),
                    accountName = col("account"),
                    accountKind = col("account_kind"),
                    bank = col("bank"),
                    accountLast4 = col("account_last4"),
                    mode = col("mode"),
                    source = col("source"),
                    needsReview = col("needs_review").lowercase() in setOf("yes", "true", "1"),
                    note = col("note"),
                    reference = col("reference"),
                    sourceKey = col("source_key"),
                    rawText = col("raw_text"),
                )
            } catch (e: Exception) {
                errors += "Row ${i + 2}: ${e.message}"
            }
        }
        return ParseResult(records, errors)
    }

    private fun parseDate(s: String): LocalDateTime =
        try {
            LocalDateTime.parse(s, DATE_FMT)
        } catch (_: Exception) {
            java.time.LocalDate.parse(s.take(10)).atStartOfDay()
        }

    private fun quote(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun splitRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else inQuotes = false
                } else cell.append(c)
            } else when (c) {
                '"' -> inQuotes = true
                ',' -> { row.add(cell.toString()); cell.clear() }
                '\r' -> {}
                '\n' -> { row.add(cell.toString()); cell.clear(); rows.add(row); row = mutableListOf() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows
    }
}
