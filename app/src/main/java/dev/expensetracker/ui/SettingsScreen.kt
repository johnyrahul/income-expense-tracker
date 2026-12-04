package dev.expensetracker.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, snackbar: SnackbarHostState, onBack: () -> Unit) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    var smsGranted by remember { mutableStateOf(vm.hasSmsPermission()) }

    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        smsGranted = result[Manifest.permission.READ_SMS] == true
        if (smsGranted) vm.scanSms()
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let(vm::exportCsv)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importCsv)
    }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            Section("Bank SMS")
            Hint("Reads bank and card alerts from your SMS inbox (last 6 months on first scan), and new ones as they arrive. Personal chats from phone numbers are skipped. Nothing leaves your phone.")
            if (smsGranted) {
                OutlinedButton(onClick = vm::scanSms, enabled = !busy) { Text("Scan SMS inbox now") }
            } else {
                Button(onClick = {
                    smsPermission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                }) { Text("Allow SMS access") }
            }

            HorizontalDivider()
            Section("Gmail")
            GmailSection(vm, busy, context)

            HorizontalDivider()
            Section("Daily cash reminder")
            ReminderSection(vm) {
                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            HorizontalDivider()
            Section("Accounts and cards")
            Hint("Created automatically from your alerts. Tap one to rename it, or to merge a duplicate into the right account.")
            val counts by vm.accountCounts.collectAsStateWithLifecycle()
            val groups = listOf(
                "Bank accounts" to accounts.filter { it.kind == AccountKinds.BANK },
                "Credit cards" to accounts.filter { it.kind == AccountKinds.CREDIT_CARD },
                "FASTag and wallets" to accounts.filter { it.kind == AccountKinds.WALLET },
                "Cash" to accounts.filter { it.kind == AccountKinds.CASH },
            )
            groups.filter { it.second.isNotEmpty() }.forEach { (title, list) ->
                Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                list.forEach { AccountRow(it, counts[it.id] ?: 0, accounts, vm) }
            }
            if (accounts.isEmpty()) Hint("None yet.")

            HorizontalDivider()
            Section("Backup (CSV)")
            Hint("Export everything to a CSV file (opens in Excel or Google Sheets). Import it on another phone to move your data. Importing twice won't create duplicates.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    exportLauncher.launch("expenses-${LocalDate.now()}.csv")
                }, enabled = !busy) { Text("Export CSV") }
                OutlinedButton(onClick = {
                    importLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"))
                }, enabled = !busy) { Text("Import CSV") }
            }
        }
    }
}

@Composable
private fun GmailSection(vm: MainViewModel, busy: Boolean, context: android.content.Context) {
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    val pending by vm.signInIntent.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        vm.onSignInResult(result.resultCode, result.data)
    }
    LaunchedEffect(pending) {
        pending?.let {
            vm.signInLaunched()
            launcher.launch(IntentSenderRequest.Builder(it.intentSender).build())
        }
    }

    GmailStatus(gmail)

    if (gmail.email.isNotBlank()) {
        if (gmail.needsSignIn) {
            Text(
                "Google needs you to sign in again (this happens about once a week while the Cloud project is in Testing mode).",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = vm::startGmailSignIn, enabled = !busy) { Text("Sign in again") }
        } else {
            OutlinedButton(onClick = vm::syncGmail, enabled = !busy) { Text("Check Gmail now") }
        }
        TextButton(onClick = vm::disconnectGmail) { Text("Disconnect") }
        Hint("New alerts are also fetched automatically every few hours.")
    } else {
        Hint("Sign in with Google to let the app read bank alert emails (read-only). Emails are downloaded and parsed on this phone only.")
        Hint("Needs a Google Cloud project with the Gmail API enabled and an Android OAuth client for this app. See \"Gmail setup\" in the project README.")
        Button(onClick = vm::startGmailSignIn, enabled = !busy) { Text("Sign in with Google") }
        TextButton(onClick = {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/johnyrahul/income-expense-tracker#gmail-setup")),
            )
        }) { Text("Open setup guide") }
    }
}

/** Always-visible Gmail status: account, what's happening now, last check, last error. */
@Composable
private fun GmailStatus(gmail: MainViewModel.GmailUi) {
    Card(Modifier.fillMaxWidth().testTag("gmailStatus")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (gmail.email.isNotBlank()) "Signed in as ${gmail.email}" else "Not signed in",
                style = MaterialTheme.typography.bodyMedium,
            )
            gmail.activity?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (gmail.lastCheckAt > 0) {
                Hint("Last check: ${formatWhen(gmail.lastCheckAt)}. Looked at ${gmail.lastScanned} emails, added ${gmail.lastAdded} transactions.")
            } else if (gmail.email.isNotBlank()) {
                Hint("Not checked yet.")
            }
            if (gmail.lastError.isNotBlank()) {
                Text(
                    "Last error (${formatWhen(gmail.lastErrorAt)}): ${gmail.lastError}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun formatWhen(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderSection(vm: MainViewModel, requestNotifications: () -> Unit) {
    var enabled by remember { mutableStateOf(vm.settings.reminderEnabled) }
    var minute by remember { mutableIntStateOf(vm.settings.reminderMinuteOfDay) }
    var picking by remember { mutableStateOf(false) }
    val timeText = LocalTime.of(minute / 60, minute % 60).format(DateTimeFormatter.ofPattern("h:mm a"))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Ask me about cash spends every day")
            Hint("At $timeText. Tap the notification to add a cash entry.")
        }
        Switch(checked = enabled, onCheckedChange = {
            enabled = it
            vm.setReminder(it, minute)
            if (it) requestNotifications()
        })
    }
    if (enabled) {
        OutlinedButton(onClick = { picking = true }) { Text("Change time ($timeText)") }
    }
    if (picking) {
        val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    minute = state.hour * 60 + state.minute
                    vm.setReminder(enabled, minute)
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
            text = { TimePicker(state = state) },
        )
    }
}

@Composable
private fun AccountRow(account: Account, txnCount: Int, all: List<Account>, vm: MainViewModel) {
    var editing by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { editing = true }.padding(vertical = 4.dp)) {
        Text(account.name)
        Hint("${accountKindLabel(account.kind)}${if (account.isSavings) " · savings" else ""} · $txnCount transactions")
    }
    if (editing) {
        var name by remember { mutableStateOf(account.name) }
        var savings by remember { mutableStateOf(account.isSavings) }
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
                    if (account.kind != AccountKinds.CASH && all.size > 1) {
                        TextButton(onClick = { editing = false; merging = true }) { Text("Merge into another account…") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.editAccount(account, name.trim(), savings)
                    editing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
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

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
