package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.Ownership
import dev.expensetracker.parser.TransactionParser

/**
 * Every account and card found in the messages. The user marks each one as theirs or not:
 * "not mine" accounts (a family member's alerts, a friend's account in a transfer) are left out of
 * totals and their future alerts are ignored. Unconfirmed ones are listed first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val counts by vm.accountCounts.collectAsStateWithLifecycle()
    val samples by vm.accountSamples.collectAsStateWithLifecycle()
    val unreviewed by vm.unreviewedAccounts.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Accounts") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        val toConfirm = accounts.filter { it.ownership == Ownership.UNKNOWN && it.kind != AccountKinds.CASH }
        val rest = accounts.filter { it !in toConfirm }
        val groups = listOf(
            "To confirm: bank accounts" to toConfirm.filter { it.kind == AccountKinds.BANK },
            "To confirm: credit cards" to toConfirm.filter { it.kind == AccountKinds.CREDIT_CARD },
            "To confirm: FASTag and wallets" to toConfirm.filter { it.kind != AccountKinds.BANK && it.kind != AccountKinds.CREDIT_CARD },
            "Your bank accounts" to rest.filter { it.kind == AccountKinds.BANK && it.ownership != Ownership.NOT_MINE },
            "Your credit cards" to rest.filter { it.kind == AccountKinds.CREDIT_CARD && it.ownership != Ownership.NOT_MINE },
            "Your FASTag and wallets" to rest.filter { it.kind == AccountKinds.WALLET && it.ownership != Ownership.NOT_MINE },
            "Cash" to rest.filter { it.kind == AccountKinds.CASH },
            "Not mine (ignored)" to rest.filter { it.ownership == Ownership.NOT_MINE },
        ).filter { it.second.isNotEmpty() }
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Hint(
                    if (unreviewed > 0) {
                        "These accounts and cards were found in your bank alerts. Mark each one Mine or Not mine. Not mine ones are left out of your totals, and their future alerts are ignored."
                    } else {
                        "Tap Edit to rename an account, mark it as savings, or merge a duplicate into another one."
                    },
                )
            }
            if (accounts.isEmpty()) item { Hint("None yet. They appear once bank alerts are read.") }
            groups.forEach { (title, list) ->
                item(key = "h-$title") {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                items(list, key = { it.id }) { a -> AccountRow(a, counts[a.id] ?: 0, samples[a.id], accounts, vm) }
            }
        }
    }
}

@Composable
private fun AccountRow(account: Account, txnCount: Int, sample: String?, all: List<Account>, vm: MainViewModel) {
    var editing by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    // A debit card is part of one bank account: offer to file its alerts under that account.
    val linkTargets = all.filter { it.id != account.id && it.kind == AccountKinds.BANK && it.bank == account.bank && it.ownership != Ownership.NOT_MINE }
    val isDebitCard = account.kind == AccountKinds.BANK && account.ownership != Ownership.NOT_MINE &&
        sample != null && TransactionParser.namesDebitCard(sample, account.last4)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { editing = true }) {
                    Text(account.name, style = MaterialTheme.typography.titleSmall)
                    Hint(
                        listOfNotNull(
                            accountKindLabel(account.kind),
                            account.bank.takeIf { it.isNotBlank() },
                            account.last4.takeIf { it.isNotBlank() }?.let { "ending $it" },
                            "savings".takeIf { account.isSavings },
                            account.defaultCategory?.let { "all $it" },
                            "$txnCount transactions",
                        ).joinToString(" · "),
                    )
                }
                TextButton(onClick = { editing = true }) { Text("Edit") }
            }
            if (account.kind != AccountKinds.CASH) {
                if (sample != null) MessageBox(sample, null, null)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = account.ownership == Ownership.MINE,
                        onClick = { vm.setOwnership(account, Ownership.MINE) },
                        label = { Text("Mine") },
                    )
                    FilterChip(
                        selected = account.ownership == Ownership.NOT_MINE,
                        onClick = { vm.setOwnership(account, Ownership.NOT_MINE) },
                        label = { Text("Not mine") },
                    )
                    if (account.ownership == Ownership.UNKNOWN) Hint("Not confirmed")
                }
                if (isDebitCard && linkTargets.isNotEmpty()) {
                    Hint("This is a debit card. Its spends and ATM withdrawals come out of one ${account.bank} account, so link it to that account.")
                    TextButton(onClick = { linking = true }) { Text("Link to its bank account…") }
                }
            }
        }
    }
    if (editing) {
        var name by remember { mutableStateOf(account.name) }
        var savings by remember { mutableStateOf(account.isSavings) }
        var defaultCategory by remember { mutableStateOf(account.defaultCategory.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") })
                    if (account.kind == AccountKinds.BANK) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Savings account")
                                Hint("For accounts you only pay into, like Sukanya Samriddhi or PPF. Deposits count as transfers, not income or spending.")
                            }
                            Switch(checked = savings, onCheckedChange = { savings = it })
                        }
                    }
                    if (account.kind == AccountKinds.CREDIT_CARD || account.kind == AccountKinds.WALLET) {
                        Picker(
                            label = "Every spend is",
                            selected = defaultCategory,
                            options = listOf("") + categoriesFor(isIncome = false, current = defaultCategory.ifEmpty { null }),
                            display = { it.ifEmpty { "Decide for each spend" } },
                            onSelect = { defaultCategory = it },
                        )
                        Hint("For a card used for one thing, like a fuel card: its spends get this category and never need review.")
                    }
                    if (account.kind != AccountKinds.CASH && all.size > 1) {
                        TextButton(onClick = { editing = false; merging = true }) { Text("Merge into another account…") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.editAccount(account, name.trim(), savings, defaultCategory.ifEmpty { null })
                    editing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
    if (linking) {
        AlertDialog(
            onDismissRequest = { linking = false },
            title = { Text("Which account is ${account.name} for?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Hint("Its $txnCount transactions move to that account, and its future alerts go there too.")
                    linkTargets.forEach { target ->
                        Text(
                            target.name,
                            Modifier.fillMaxWidth().clickable {
                                vm.mergeAccounts(account, target)
                                linking = false
                            }.padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { linking = false }) { Text("Cancel") } },
        )
    }
    if (merging) {
        AlertDialog(
            onDismissRequest = { merging = false },
            title = { Text("Merge ${account.name} into…") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Hint("Its $txnCount transactions move to the account you pick, and future alerts for it go there too.")
                    all.filter { it.id != account.id && it.kind != AccountKinds.CASH }.forEach { target ->
                        Text(
                            "${target.name} (${accountKindLabel(target.kind)})",
                            Modifier.fillMaxWidth().clickable {
                                vm.mergeAccounts(account, target)
                                merging = false
                            }.padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { merging = false }) { Text("Cancel") } },
        )
    }
}

