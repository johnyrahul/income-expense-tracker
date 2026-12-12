package dev.expensetracker.wear

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.CompactButton
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import androidx.wear.remote.interactions.RemoteActivityHelper
import dev.expensetracker.watchsync.WatchMonth
import dev.expensetracker.watchsync.WatchPaths
import dev.expensetracker.watchsync.WatchSnapshot
import dev.expensetracker.watchsync.WatchTxn
import kotlinx.coroutines.flow.StateFlow

/** The Transactions filters, cut down from the phone's chips. */
enum class Filter(val label: String) { ALL("All"), SPENT("Spent"), INCOME("Income"), REVIEW("Needs review") }

private val WearColors = Colors(
    primary = Palette.income,
    onPrimary = Color.Black,
    secondary = Palette.invest,
    surface = Palette.surface,
)

/** Data older than this gets a "phone not nearby" note. */
private const val STALE_MS = 6 * 60 * 60 * 1000L

@Composable
fun WearApp(phoneReached: StateFlow<Boolean?>, onRetry: () -> Unit) {
    val snapshot by SnapshotStore.snapshot.collectAsStateWithLifecycle()
    val reached by phoneReached.collectAsStateWithLifecycle()
    // Shared by the screens: which month (index into snapshot.months, 0 = newest) and filter.
    var monthIndex by rememberSaveable { mutableStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var account by rememberSaveable { mutableStateOf<String?>(null) }
    MaterialTheme(colors = WearColors) {
        val s = snapshot
        if (s == null || s.months.isEmpty()) {
            NoData(reached, onRetry)
            return@MaterialTheme
        }
        val index = monthIndex.coerceIn(0, s.months.lastIndex)
        val month = s.months[index]
        val nav = rememberSwipeDismissableNavController()
        SwipeDismissableNavHost(navController = nav, startDestination = "overview") {
            composable("overview") {
                Overview(
                    s, month, index, reached,
                    onMonth = { monthIndex = it },
                    onTransactions = { f, a -> filter = f; account = a; nav.navigate("txns") },
                )
            }
            composable("txns") {
                Transactions(
                    month, filter, account,
                    onFilter = { nav.navigate("filter") },
                    onClearAccount = { account = null },
                    onOpen = { nav.navigate("detail/$it") },
                )
            }
            composable("filter") {
                FilterScreen(
                    s, index, filter,
                    onMonth = { monthIndex = it },
                    onPick = { filter = it; nav.popBackStack() },
                )
            }
            composable("detail/{id}") { entry ->
                val id = entry.arguments?.getString("id")?.toLongOrNull()
                val txn = s.months.asSequence().flatMap { it.txns }.firstOrNull { it.id == id }
                if (txn != null) Detail(txn) else Message("This transaction is no longer on the watch.")
            }
        }
    }
}

/** A scrolling screen in the watch's own style: items grow towards the centre, bezel scrolls it. */
@Composable
private fun Screen(state: ScalingLazyListState = rememberScalingLazyListState(), content: ScalingLazyListScope.() -> Unit) {
    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = state) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxWidth(),
            state = state,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

@Composable
private fun Overview(
    s: WatchSnapshot,
    m: WatchMonth,
    index: Int,
    reached: Boolean?,
    onMonth: (Int) -> Unit,
    onTransactions: (Filter, String?) -> Unit,
) {
    Screen {
        item { MonthSwitcher(s, index, onMonth) }
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Spent", fontSize = 12.sp, color = Palette.muted)
                Text(formatPaise(m.spentPaise), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Palette.spend)
                change(m.spentChange, m.compareLabel)?.let { Text(it, fontSize = 11.sp, color = Palette.muted, textAlign = TextAlign.Center) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Total("Income", formatPaise(m.incomePaise), Palette.income)
                val waiting = m.salaryDueDay != null
                Total(
                    "Left over",
                    if (waiting) "—" else formatPaise(m.leftOverPaise),
                    if (m.leftOverPaise >= 0 || waiting) Palette.income else Palette.spend,
                )
            }
        }
        item { Total("Invested", formatPaise(m.investedPaise), Palette.invest) }
        m.salaryDueDay?.let { day ->
            item {
                Text(
                    "No salary yet. It usually arrives around the ${ordinal(day)}.",
                    fontSize = 11.sp, color = Palette.muted, textAlign = TextAlign.Center,
                )
            }
        }
        if (m.reviewCount > 0) {
            item {
                CompactChip(
                    onClick = { onTransactions(Filter.REVIEW, null) },
                    label = { Text("${m.reviewCount} to review", color = Palette.warn) },
                    colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF3A2512)),
                )
            }
        }
        if (m.cards.isNotEmpty() || m.banks.isNotEmpty() || m.other.isNotEmpty()) {
            item { ListHeader { Text("Spent by card & account", textAlign = TextAlign.Center) } }
            group("Credit cards", m.cards, onTransactions)
            group("Bank accounts", m.banks, onTransactions)
            group(null, m.other, onTransactions)
        }
        if (m.invested.isNotEmpty()) {
            item { ListHeader { Text("Invested by platform") } }
            items(m.invested) { Line(it.name, it.paise, Palette.invest) }
        }
        if (m.topCategories.isNotEmpty()) {
            item { ListHeader { Text("Top spending") } }
            items(m.topCategories.take(3)) { Line(it.name, it.paise, Palette.category(it.name)) }
        }
        item {
            Chip(
                onClick = { onTransactions(Filter.ALL, null) },
                label = { Text("Transactions") },
                secondaryLabel = { Text("${m.txns.size} in ${shortMonth(m.month)}") },
                colors = ChipDefaults.primaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item { SyncNote(s, reached) }
    }
}

private fun ScalingLazyListScope.group(
    title: String?,
    lines: List<dev.expensetracker.watchsync.WatchLine>,
    onTransactions: (Filter, String?) -> Unit,
) {
    if (lines.isEmpty()) return
    title?.let { t ->
        item { Text("$t · ${formatPaise(lines.sumOf { it.paise })}", fontSize = 12.sp, color = Palette.muted) }
    }
    items(lines) { l ->
        Chip(
            onClick = { onTransactions(Filter.SPENT, l.name) },
            label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            secondaryLabel = { Text(formatPaise(l.paise), color = Palette.spend) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MonthSwitcher(s: WatchSnapshot, index: Int, onMonth: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        // Older months are further down the list.
        CompactButton(onClick = { onMonth(index + 1) }, enabled = index < s.months.lastIndex) { Text("‹") }
        Text(formatMonth(s.months[index].month), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 4.dp))
        CompactButton(onClick = { onMonth(index - 1) }, enabled = index > 0) { Text("›") }
    }
}

@Composable
private fun Total(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 11.sp, color = Palette.muted)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun Line(name: String, paise: Long, dot: Color) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(6.dp))
        Text(name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(formatPaise(paise), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SyncNote(s: WatchSnapshot, reached: Boolean?) {
    val stale = System.currentTimeMillis() - s.builtAt > STALE_MS
    val text = when {
        stale && reached == false -> "Phone not nearby. Data from ${formatSynced(s.builtAt)}."
        else -> "Synced from phone ${formatSynced(s.builtAt)}"
    }
    Text(text, fontSize = 10.sp, color = if (stale) Palette.warn else Palette.muted, textAlign = TextAlign.Center)
}

/** "8% more than 1–12 Nov", or null when there is nothing to compare with. */
private fun change(pct: Int?, vs: String): String? {
    pct ?: return null
    val than = vs.removePrefix("vs ")
    return when {
        pct > 0 -> "$pct% more than $than"
        pct < 0 -> "${-pct}% less than $than"
        else -> "Same as $than"
    }
}

private fun WatchMonth.filtered(filter: Filter, account: String?): List<WatchTxn> = txns.filter { t ->
    val byFilter = when (filter) {
        Filter.ALL -> true
        Filter.SPENT -> t.bucket == "SPENT" || t.bucket == "REFUND"
        Filter.INCOME -> t.bucket == "INCOME"
        Filter.REVIEW -> t.needsReview
    }
    byFilter && (account == null || t.account == account)
}

@Composable
private fun Transactions(
    m: WatchMonth,
    filter: Filter,
    account: String?,
    onFilter: () -> Unit,
    onClearAccount: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val list = remember(m, filter, account) { m.filtered(filter, account) }
    Screen {
        item { Text("Transactions", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        item {
            CompactChip(
                onClick = onFilter,
                label = { Text("${shortMonth(m.month)} · ${filter.label} ▾") },
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
        account?.let { a ->
            item {
                CompactChip(
                    onClick = onClearAccount,
                    label = { Text("$a  ✕", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
        if (list.isEmpty()) {
            item {
                Text(
                    if (filter == Filter.REVIEW) "All caught up. Nothing to review." else "Nothing here this month.",
                    fontSize = 12.sp, color = Palette.muted, textAlign = TextAlign.Center,
                )
            }
        }
        list.groupBy { it.timestamp.toLocalDate() }.forEach { (day, rows) ->
            item { Text(formatDay(day), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.income) }
            items(rows, key = { it.id }) { TxnChip(it) { onOpen(it.id) } }
        }
    }
}

@Composable
private fun TxnChip(t: WatchTxn, onClick: () -> Unit) {
    val color = Palette.category(t.category)
    Chip(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ChipDefaults.secondaryChipColors(),
        icon = { Letter(t.category, color, 24) },
        label = {
            Text(t.merchant.ifBlank { t.category }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(
                (if (t.isIncome) "+" else "") + formatPaise(t.amountPaise),
                fontWeight = FontWeight.SemiBold,
                color = if (t.isIncome) Palette.income else Color.Unspecified,
                modifier = Modifier.padding(start = 4.dp),
            )
        },
        secondaryLabel = {
            val where = t.account ?: "Cash / manual"
            Text(
                if (t.needsReview) "● Review · $where" else where,
                color = if (t.needsReview) Palette.warn else Palette.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun Letter(category: String, color: Color, size: Int) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(color.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            category.firstOrNull { it.isLetter() }?.uppercase() ?: "•",
            fontSize = (size / 2).sp, fontWeight = FontWeight.Bold, color = color,
        )
    }
}

@Composable
private fun FilterScreen(s: WatchSnapshot, index: Int, current: Filter, onMonth: (Int) -> Unit, onPick: (Filter) -> Unit) {
    val m = s.months[index.coerceIn(0, s.months.lastIndex)]
    Screen {
        item { Text("Show", fontSize = 12.sp, color = Palette.muted) }
        items(Filter.entries) { f ->
            val label = if (f == Filter.REVIEW && m.reviewCount > 0) "${f.label} (${m.reviewCount})" else f.label
            Chip(
                onClick = { onPick(f) },
                label = { Text(label, color = if (f == Filter.REVIEW && f != current) Palette.warn else Color.Unspecified) },
                colors = if (f == current) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item { MonthSwitcher(s, index.coerceIn(0, s.months.lastIndex), onMonth) }
    }
}

@Composable
private fun Detail(t: WatchTxn) {
    val context = LocalContext.current
    Screen {
        item { Letter(t.category, Palette.category(t.category), 34) }
        item {
            Text(
                t.merchant.ifBlank { t.category }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        item {
            Text(
                (if (t.isIncome) "+" else "") + formatPaise(t.amountPaise),
                fontSize = 26.sp, fontWeight = FontWeight.Bold,
                color = if (t.isIncome) Palette.income else Palette.spend,
            )
        }
        item {
            Text(
                "${t.category} · ${t.account ?: "Cash / manual"}",
                fontSize = 12.sp, color = Palette.muted, textAlign = TextAlign.Center,
            )
        }
        item { Text(formatDateTime(t.timestamp), fontSize = 12.sp, color = Palette.muted) }
        if (t.needsReview) item { Text("● Needs review", fontSize = 11.sp, color = Palette.warn) }
        item {
            Chip(
                onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WatchPaths.OPEN_TXN_URI + t.id))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                    runCatching { RemoteActivityHelper(context).startRemoteActivity(intent, null) }
                    Toast.makeText(context, "Opening on your phone", Toast.LENGTH_SHORT).show()
                },
                label = { Text("Open on phone") },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NoData(reached: Boolean?, onRetry: () -> Unit) {
    Screen {
        item { Text("Expense Tracker", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        item {
            Text(
                when (reached) {
                    null -> "Getting your data from the phone…"
                    true -> "Waiting for the phone. Open Expense Tracker on your phone if this takes long."
                    false -> "Phone not nearby. Keep your phone close, with Expense Tracker installed."
                },
                fontSize = 12.sp, color = Palette.muted, textAlign = TextAlign.Center,
            )
        }
        if (reached != null) {
            item {
                Chip(
                    onClick = onRetry,
                    label = { Text("Try again") },
                    colors = ChipDefaults.primaryChipColors(),
                )
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Screen { item { Text(text, fontSize = 12.sp, color = Palette.muted, textAlign = TextAlign.Center) } }
}
