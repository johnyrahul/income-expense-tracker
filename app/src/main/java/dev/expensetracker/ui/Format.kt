package dev.expensetracker.ui

import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val INDIA = Locale("en", "IN")
private val rupees: NumberFormat = NumberFormat.getCurrencyInstance(INDIA).apply {
    currency = java.util.Currency.getInstance("INR")
}

/** ₹1,20,345.50 (Indian digit grouping). Whole rupees drop the decimals. */
fun formatPaise(paise: Long): String {
    val f = rupees.clone() as NumberFormat
    if (paise % 100 == 0L) f.maximumFractionDigits = 0 else f.minimumFractionDigits = 2
    return f.format(BigDecimal.valueOf(paise, 2))
}

/** "1234.5" -> 123450 paise; null if not a valid positive amount. */
fun parseRupees(input: String): Long? = try {
    BigDecimal(input.replace(",", "").trim()).movePointRight(2).toLong().takeIf { it > 0 }
} catch (_: Exception) {
    null
}

fun Long.toLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

private val DAY_FMT = DateTimeFormatter.ofPattern("EEE, d MMM", INDIA)
private val FULL_FMT = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", INDIA)
fun formatDay(d: LocalDate): String = DAY_FMT.format(d)
fun formatDateTime(millis: Long): String = FULL_FMT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
