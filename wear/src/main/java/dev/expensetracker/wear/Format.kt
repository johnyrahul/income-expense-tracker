package dev.expensetracker.wear

import androidx.compose.ui.graphics.Color
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

private val INDIA = Locale("en", "IN")

/** ₹1,20,345 (Indian grouping), paise only when there are any. Same as the phone app. */
fun formatPaise(paise: Long): String {
    val f = NumberFormat.getCurrencyInstance(INDIA).apply { currency = Currency.getInstance("INR") }
    if (paise % 100 == 0L) f.maximumFractionDigits = 0 else f.minimumFractionDigits = 2
    return f.format(BigDecimal.valueOf(paise, 2))
}

fun Long.toLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

private val MONTH_FMT = DateTimeFormatter.ofPattern("MMM yyyy", INDIA)
private val DAY_FMT = DateTimeFormatter.ofPattern("EEE, d MMM", INDIA)
private val TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", INDIA)
private val FULL_FMT = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", INDIA)

fun formatMonth(month: String): String = runCatching { MONTH_FMT.format(YearMonth.parse(month)) }.getOrDefault(month)
fun shortMonth(month: String): String = runCatching {
    YearMonth.parse(month).month.getDisplayName(java.time.format.TextStyle.SHORT, INDIA)
}.getOrDefault(month)

fun formatDay(d: LocalDate): String {
    val today = LocalDate.now()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> DAY_FMT.format(d)
    }
}

fun formatDateTime(millis: Long): String = FULL_FMT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

/** "4:12 PM" today, else "2 days ago" style. */
fun formatSynced(millis: Long, now: Long = System.currentTimeMillis()): String {
    val mins = (now - millis) / 60_000
    return when {
        mins < 1 -> "just now"
        mins < 12 * 60 && Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now() ->
            TIME_FMT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
        mins < 24 * 60 -> "${mins / 60} h ago"
        else -> "${mins / (24 * 60)} days ago".replace("1 days", "1 day")
    }
}

/** "1st", "2nd", "23rd". */
fun ordinal(day: Int): String {
    val suffix = if (day in 11..13) "th" else when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    return "$day$suffix"
}

object Palette {
    val spend = Color(0xFFFB923C)
    val income = Color(0xFF5FD0A8)
    val invest = Color(0xFF86AEFF)
    val warn = Color(0xFFFDBA74)
    val muted = Color(0xFF9AA4B2)
    val surface = Color(0xFF1B1E23)
    private val categories = listOf(
        Color(0xFFFB923C), Color(0xFF86AEFF), Color(0xFF5FD0A8), Color(0xFFE9B949), Color(0xFFC79BFF),
        Color(0xFFF47FA4), Color(0xFF5CC8DE), Color(0xFFA3D45C), Color(0xFFF87171), Color(0xFFB69CFF),
    )
    private val neutral = setOf("Credit Card Bill", "Self Transfer", "Lending", "Transfers", "Other")

    fun category(name: String): Color =
        if (name in neutral) muted else categories[Math.floorMod(name.lowercase().hashCode(), categories.size)]
}
