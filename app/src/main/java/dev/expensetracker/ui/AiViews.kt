package dev.expensetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.ai.AiStatus
import dev.expensetracker.data.AiCheck
import dev.expensetracker.data.AiVerdicts
import dev.expensetracker.data.Txn

/** Whether "Ask AI" and suggestions are shown: the toggle is on and the phone has the model (or can get it). */
@Composable
fun aiShown(vm: MainViewModel): Boolean {
    val on by vm.smartSuggestions.collectAsStateWithLifecycle()
    val status by vm.aiStatus.collectAsStateWithLifecycle()
    return on && status != AiStatus.UNAVAILABLE && status != AiStatus.CHECKING
}

/** A transaction the AI held back as a likely offer: "It's real" or "Not a transaction". */
@Composable
fun HeldOfferBox(check: AiCheck, onReal: () -> Unit, onNotATransaction: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().testTag("heldOffer"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                Text("Looks like an offer, not a real payment", fontWeight = FontWeight.SemiBold)
            }
            if (check.reason.isNotBlank()) Text(check.reason, style = MaterialTheme.typography.bodySmall)
            Text(
                "Left out of your totals until you answer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReal, modifier = Modifier.testTag("itsReal")) { Text("It's real") }
                FilledTonalButton(onClick = onNotATransaction, modifier = Modifier.testTag("notATransaction")) { Text("Not a transaction") }
            }
        }
    }
}

/** A category the AI suggests, with one-tap Accept. */
@Composable
fun AiCategoryHint(category: String, reason: String, onAccept: () -> Unit, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("aiCategoryHint")) {
        Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text("AI suggests: $category", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            if (reason.isNotBlank()) {
                Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "Accept also uses it for future payments to this payee.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onDismiss) { Text("Dismiss") }
        FilledTonalButton(onClick = onAccept, modifier = Modifier.testTag("acceptAiCategory")) { Text("Accept") }
    }
}

/** The transaction screen's "Ask AI" button and its answer. */
@Composable
fun AskAiSection(vm: MainViewModel, t: Txn, check: AiCheck?, onDeleted: () -> Unit) {
    val asking by vm.asking.collectAsStateWithLifecycle()
    val busy = t.id in asking
    val open = check?.takeIf { !it.settled }
    when {
        open?.held == true -> HeldOfferBox(open, { vm.keepAsReal(t.id) }, { vm.delete(t.id); onDeleted() })
        open != null -> Card(Modifier.fillMaxWidth().testTag("aiAnswer")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        when (open.verdict) {
                            AiVerdicts.OFFER -> "Looks like an offer, not a real payment"
                            AiVerdicts.REAL -> "Looks like a real payment"
                            else -> "The AI isn't sure"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (open.reason.isNotBlank()) Text(open.reason, style = MaterialTheme.typography.bodySmall)
                open.category?.let {
                    Text("Suggested category: $it", style = MaterialTheme.typography.bodyMedium)
                    if (t.merchant.isNotBlank()) {
                        Text(
                            "Apply also uses it for future \"${t.merchant}\" payments.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (open.verdict == AiVerdicts.OFFER) {
                        FilledTonalButton(onClick = { vm.delete(t.id); onDeleted() }, modifier = Modifier.testTag("notATransaction")) {
                            Text("Not a transaction")
                        }
                    } else {
                        open.category?.let { c ->
                            FilledTonalButton(onClick = { vm.acceptAiCategory(t.id, c) }, modifier = Modifier.testTag("applyAi")) { Text("Apply") }
                        }
                    }
                    TextButton(onClick = { vm.dismissAi(t.id) }, modifier = Modifier.testTag("dismissAi")) { Text("Dismiss") }
                }
            }
        }
        else -> OutlinedButton(onClick = { vm.askAi(t.id) }, enabled = !busy, modifier = Modifier.testTag("askAi")) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  Asking the on-device AI…")
            } else {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                Text("  Ask AI (on this phone)")
            }
        }
    }
}
