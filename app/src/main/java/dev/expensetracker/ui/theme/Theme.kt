package dev.expensetracker.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Appearance chosen in Settings. Stored by its ordinal, so keep the order. */
enum class ThemeMode(val label: String, val hint: String) {
    SYSTEM("Use phone setting", "Follows Android's light or dark mode"),
    LIGHT("Light", ""),
    DARK("Dark", ""),
}

/** Colours for money amounts and category bars, one set per light and dark. */
@Immutable
data class MoneyColors(
    val income: Color,
    val spend: Color,
    val invest: Color,
    val warn: Color,
    /** Category colours, biggest category first; the last one is for the rest. */
    val categories: List<Color>,
)

private val LightMoney = MoneyColors(
    income = Color(0xFF0F7B5F),
    spend = Color(0xFFB4410C),
    invest = Color(0xFF2459D1),
    warn = Color(0xFFB4410C),
    categories = listOf(
        Color(0xFFC2410C), Color(0xFF2459D1), Color(0xFF0F7B5F), Color(0xFFA16207),
        Color(0xFF7C3AED), Color(0xFFBE185D), Color(0xFF6B7280),
    ),
)

private val DarkMoney = MoneyColors(
    income = Color(0xFF5FD0A8),
    spend = Color(0xFFFB923C),
    invest = Color(0xFF86AEFF),
    warn = Color(0xFFFB923C),
    categories = listOf(
        Color(0xFFFB923C), Color(0xFF86AEFF), Color(0xFF5FD0A8), Color(0xFFE9B949),
        Color(0xFFC79BFF), Color(0xFFF47FA4), Color(0xFF9AA4B2),
    ),
)

val LocalMoneyColors = staticCompositionLocalOf { LightMoney }

/**
 * One colour per category, so rows can be told apart at a glance. Known categories have a fixed
 * colour; the user's own categories get one picked from their name. Money that isn't income or
 * spending (transfers, card bills, lending) is grey.
 */
private val LightCategoryPalette = listOf(
    Color(0xFFC2410C), Color(0xFF2459D1), Color(0xFF0F7B5F), Color(0xFFA16207), Color(0xFF7C3AED),
    Color(0xFFBE185D), Color(0xFF0E7490), Color(0xFF4D7C0F), Color(0xFFB91C1C), Color(0xFF6D28D9),
    Color(0xFF9A3412), Color(0xFF1D4ED8),
)
private val DarkCategoryPalette = listOf(
    Color(0xFFFB923C), Color(0xFF86AEFF), Color(0xFF5FD0A8), Color(0xFFE9B949), Color(0xFFC79BFF),
    Color(0xFFF47FA4), Color(0xFF5CC8DE), Color(0xFFA3D45C), Color(0xFFF87171), Color(0xFFB69CFF),
    Color(0xFFFDBA74), Color(0xFF93C5FD),
)
private val CATEGORY_SLOT = mapOf(
    "Food & Dining" to 0, "Groceries" to 2, "Shopping" to 1, "Transport" to 6, "Fuel" to 3,
    "Bills & Utilities" to 4, "Rent" to 10, "Entertainment" to 5, "Health" to 8, "Travel" to 11,
    "Education" to 9, "EMI & Loans" to 10, "Investments" to 1, "Insurance" to 6, "Cash Withdrawal" to 3,
    "Personal Care" to 5, "Gifts & Donations" to 8, "Local Shop" to 7, "Services" to 9, "Payments" to 11,
    "Salary" to 2, "Refund" to 7, "Interest" to 2, "Business" to 6,
)
private val NEUTRAL_CATEGORIES = setOf("Credit Card Bill", "Self Transfer", "Lending", "Transfers", "Other")

val LocalDarkTheme = staticCompositionLocalOf { false }

/** The colour of [category] in the current theme. */
@Composable
fun categoryColor(category: String): Color {
    val dark = LocalDarkTheme.current
    if (category in NEUTRAL_CATEGORIES) return if (dark) Color(0xFF9AA4B2) else Color(0xFF6B7280)
    val palette = if (dark) DarkCategoryPalette else LightCategoryPalette
    val slot = CATEGORY_SLOT[category] ?: Math.floorMod(category.lowercase().hashCode(), palette.size)
    return palette[slot]
}

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0F7B5F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF1EA),
    onPrimaryContainer = Color(0xFF06231A),
    secondaryContainer = Color(0xFFDDF1EA),
    onSecondaryContainer = Color(0xFF14171C),
    tertiaryContainer = Color(0xFFFDECDC),
    onTertiaryContainer = Color(0xFF6B2A07),
    background = Color(0xFFF6F7F9),
    onBackground = Color(0xFF14171C),
    surface = Color(0xFFF6F7F9),
    onSurface = Color(0xFF14171C),
    surfaceVariant = Color(0xFFEEF0F3),
    onSurfaceVariant = Color(0xFF5B6472),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
    outline = Color(0xFFB4BAC4),
    outlineVariant = Color(0xFFE3E6EB),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF5FD0A8),
    onPrimary = Color(0xFF06231A),
    primaryContainer = Color(0xFF1F3A31),
    onPrimaryContainer = Color(0xFFDDF1EA),
    secondaryContainer = Color(0xFF1F3A31),
    onSecondaryContainer = Color(0xFFE8ECF1),
    tertiaryContainer = Color(0xFF3A2616),
    onTertiaryContainer = Color(0xFFFDD9B5),
    background = Color(0xFF0F1216),
    onBackground = Color(0xFFE8ECF1),
    surface = Color(0xFF0F1216),
    onSurface = Color(0xFFE8ECF1),
    surfaceVariant = Color(0xFF262C35),
    onSurfaceVariant = Color(0xFF9AA4B2),
    surfaceContainerLowest = Color(0xFF14181E),
    surfaceContainerLow = Color(0xFF1A1F26),
    surfaceContainer = Color(0xFF1A1F26),
    surfaceContainerHigh = Color(0xFF1F252D),
    surfaceContainerHighest = Color(0xFF242A33),
    outline = Color(0xFF454D59),
    outlineVariant = Color(0xFF2A313B),
)

/** Whether [mode] means dark right now. */
@Composable
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun ExpenseTrackerTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = isDark(mode)
    CompositionLocalProvider(
        LocalMoneyColors provides if (dark) DarkMoney else LightMoney,
        LocalDarkTheme provides dark,
    ) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, content = content)
    }
}
