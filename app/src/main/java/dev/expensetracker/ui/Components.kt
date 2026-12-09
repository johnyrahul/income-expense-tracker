package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.parser.InvestmentPlatforms
import dev.expensetracker.parser.MonthOverview
import dev.expensetracker.ui.theme.LocalMoneyColors
import dev.expensetracker.ui.theme.categoryColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip

val IncomeColor: Color @Composable get() = LocalMoneyColors.current.income
val ExpenseColor: Color @Composable get() = LocalMoneyColors.current.spend
val InvestedColor: Color @Composable get() = LocalMoneyColors.current.invest

@Composable
fun amountColor(isIncome: Boolean): Color = if (isIncome) IncomeColor else MaterialTheme.colorScheme.onSurface

/** A read-only text field that opens a menu of [options]. */
@Composable
fun <T> Picker(
    label: String,
    selected: T,
    options: List<T>,
    display: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedTextField(
            value = display(selected),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) },
            modifier = Modifier.fillMaxWidth(),
        )
        // Transparent layer on top so the whole field opens the menu.
        Surface(
            color = Color.Transparent,
            modifier = Modifier.matchParentSize().clickable { open = true },
        ) {}
        // A dialog rather than a dropdown menu: long lists (categories) scroll inside it and every
        // option stays above the navigation bar. A dropdown drawn edge-to-edge let the last items
        // fall behind the gesture bar on some phones (Galaxy S25), where they couldn't be tapped.
        if (open) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { open = false },
                title = { Text(label) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        options.forEach { opt ->
                            val isSelected = opt == selected
                            Text(
                                display(opt),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else null,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onSelect(opt); open = false }
                                    .padding(vertical = 14.dp),
                            )
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { androidx.compose.material3.TextButton(onClick = { open = false }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
fun TxnRow(item: TxnWithAccount, showPaidWith: Boolean = false, onClick: () -> Unit) {
    val t = item.txn
    val catColor = categoryColor(t.category)
    Row(
        modifier = Modifier.fillMaxWidth()
            // A light wash of the category's colour, so rows can be scanned by category.
            .background(catColor.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(catColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                t.category.firstOrNull { it.isLetter() }?.uppercase() ?: "•",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = catColor,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                t.merchant.ifBlank { t.category },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t.needsReview) ReviewBadge()
                val platform = remember(t.rawText, t.merchant, t.category) {
                    if (t.category == MonthOverview.INVESTMENTS || t.category == Categorizer.INTEREST) {
                        InvestmentPlatforms.of("${t.merchant} ${t.rawText}")
                    } else null
                }
                platform?.let { PlatformBadge(it) }
                val paidWith = if (showPaidWith) PaidWith.paidWithOf(item.account) else null
                if (paidWith != null) PaidWithBadge(item.account!!.name, paidWith)
                Text(
                    t.category,
                    style = MaterialTheme.typography.bodySmall,
                    color = catColor,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                item.account?.name?.takeIf { paidWith == null }?.let {
                    Text(
                        "· $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val excluded = t.category in Categorizer.NON_SPEND_CATEGORIES
        Text(
            (if (t.isIncome) "+" else "−") + formatPaise(t.amountPaise),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = if (excluded) MaterialTheme.colorScheme.onSurfaceVariant else amountColor(t.isIncome),
        )
    }
}

/** The investment platform (Paytm Money, Groww, Wint Wealth) an investment was made on. */
@Composable
fun PlatformBadge(name: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.extraSmall) {
        Text(
            name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/** The credit card or bank account a spend was paid with, by the name the user gave it. */
@Composable
fun PaidWithBadge(name: String, paidWith: PaidWith) {
    val card = paidWith == PaidWith.CARD
    Surface(
        color = if (card) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = Modifier.testTag(if (card) "cardBadge" else "bankBadge"),
    ) {
        val fg = if (card) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        ) {
            androidx.compose.material3.Icon(
                if (card) Icons.Default.CreditCard
                else Icons.Default.AccountBalance,
                contentDescription = if (card) "Credit card" else "Bank account",
                tint = fg,
                modifier = Modifier.size(12.dp),
            )
            Text(
                name,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 140.dp),
            )
        }
    }
}

@Composable
fun ReviewBadge() {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.extraSmall) {
        Text(
            "Review",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

fun accountKindLabel(kind: String) = when (kind) {
    AccountKinds.CREDIT_CARD -> "Credit card"
    AccountKinds.CASH -> "Cash"
    AccountKinds.WALLET -> "FASTag / wallet"
    else -> "Bank account"
}

/** The user's own categories (added from the review queue), loaded by [MainViewModel]. */
object CustomCategories {
    val expense = androidx.compose.runtime.mutableStateListOf<String>()
    val income = androidx.compose.runtime.mutableStateListOf<String>()
}

fun categoriesFor(isIncome: Boolean, current: String? = null): List<String> {
    val preset = if (isIncome) Categorizer.INCOME_CATEGORIES else Categorizer.EXPENSE_CATEGORIES
    val custom = (if (isIncome) CustomCategories.income else CustomCategories.expense).filter { it !in preset }
    // The user's own categories go just before "Other".
    val base = preset.filter { it != Categorizer.OTHER } + custom + Categorizer.OTHER
    return if (current != null && current !in base) base + current else base
}

/** The original alert, so the user can check what the app read. */
@Composable
fun MessageBox(text: String, sender: String?, receivedAt: Long?, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val header = listOfNotNull(sender?.let { "From $it" }, receivedAt?.let { formatDateTime(it) }).joinToString(" · ")
            if (header.isNotBlank()) {
                Text(header, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(text.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Category choice. For money leaving or entering a bank account, first asks what it was:
 * spending (or income), a transfer between your own accounts, or a credit card bill payment;
 * only spending/income then needs a category.
 */
@Composable
fun CategoryChooser(isIncome: Boolean, accountKind: String?, category: String, label: String = "Category", onChange: (String) -> Unit) {
    val askKind = accountKind == AccountKinds.BANK
    if (!askKind) {
        Picker(label = label, selected = category, options = categoriesFor(isIncome, category), display = { it }, onSelect = onChange)
        return
    }
    val nonSpend = setOf(Categorizer.SELF_TRANSFER, Categorizer.CARD_BILL, Categorizer.LENDING)
    // Remember the last spending category so switching kinds back and forth doesn't lose it.
    var lastSpend by remember { mutableStateOf(if (category in nonSpend) Categorizer.OTHER else category) }
    if (category !in nonSpend) lastSpend = category
    val kinds = buildList {
        add((if (isIncome) "Income" else "Expense") to lastSpend)
        add("Self transfer" to Categorizer.SELF_TRANSFER)
        if (!isIncome) add("Card bill" to Categorizer.CARD_BILL)
        add((if (isIncome) "Paid back" else "Lent") to Categorizer.LENDING)
    }
    Text("What was it?", style = MaterialTheme.typography.labelLarge)
    // Wraps onto a second line on narrow screens instead of squeezing the last chip.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        kinds.forEach { (name, value) ->
            val selected = if (value in nonSpend) category == value else category !in nonSpend
            androidx.compose.material3.FilterChip(
                selected = selected,
                onClick = { if (!selected) onChange(value) },
                label = { Text(name) },
            )
        }
    }
    if (category !in nonSpend) {
        Picker(
            label = label,
            selected = category,
            options = categoriesFor(isIncome, category).filter { it !in nonSpend },
            display = { it },
            onSelect = onChange,
        )
    } else {
        Text(
            if (category == Categorizer.CARD_BILL) "Paying your own credit card. Not counted as spending."
            else "Between your own accounts. Not counted as income or spending.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Padding for a screen's main content inside a Scaffold. With edge-to-edge the window no
 * longer resizes for the keyboard, so the content must shrink itself (imePadding) or the
 * keyboard covers the field being typed in. consumeWindowInsets stops the navigation-bar
 * inset already in [padding] from being added twice while the keyboard is open.
 */
fun Modifier.screenContent(padding: PaddingValues): Modifier =
    this.padding(padding).consumeWindowInsets(padding).imePadding()
