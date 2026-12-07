package dev.expensetracker.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.Ownership
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, snackbar: SnackbarHostState, onBack: () -> Unit, onAccounts: () -> Unit) {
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
            modifier = Modifier.fillMaxSize().screenContent(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            Section("Gmail")
            GmailSection(vm, busy, context)

            HorizontalDivider()
            Section("Bank SMS")
            if (smsGranted) {
                // Re-read after each scan (busy flips back to false).
                val scanned = remember(busy) { vm.settings.smsScannedCount }
                val lastScan = remember(busy) { vm.settings.lastSmsScan }
                Text(
                    if (lastScan > 0) "$scanned SMS scanned" else "Not scanned yet",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("smsScanned"),
                )
                if (lastScan > 0) Hint("Last scan: ${formatWhen(lastScan)}")

                OutlinedButton(onClick = vm::scanSms, enabled = !busy) { Text("Scan SMS inbox now") }
            } else {
                Hint("Reads bank and card alerts from your SMS inbox (last 6 months on first scan), and new ones as they arrive. Nothing leaves your phone.")
                Button(onClick = {
                    smsPermission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                }) { Text("Allow SMS access") }
            }

            HorizontalDivider()
            Section("Daily cash reminder")
            ReminderSection(vm) {
                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            HorizontalDivider()
            Section("Accounts and cards")
            val unreviewed by vm.unreviewedAccounts.collectAsStateWithLifecycle()
            Hint("Accounts and cards are found automatically from your alerts. Mark which ones are yours, rename them, or merge duplicates.")
            val mine = accounts.filter { it.ownership == Ownership.MINE }
            listOf(
                "Bank accounts" to mine.filter { it.kind == AccountKinds.BANK },
                "Credit cards" to mine.filter { it.kind == AccountKinds.CREDIT_CARD },
                "FASTag and wallets" to mine.filter { it.kind == AccountKinds.WALLET },
                "Cash" to mine.filter { it.kind == AccountKinds.CASH },
            ).filter { it.second.isNotEmpty() }.forEach { (title, list) ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("$title (${list.size})", style = MaterialTheme.typography.titleSmall)
                        list.forEach { a ->
                            Text(
                                a.name + if (a.isSavings) " · savings" else "",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            if (mine.none { it.kind != AccountKinds.CASH }) {
                Hint("You haven't marked any accounts or cards as yours yet.")
            }
            OutlinedButton(onClick = onAccounts) {
                Text(if (unreviewed > 0) "Review accounts ($unreviewed to confirm)" else "Manage accounts (${accounts.size})")
            }

            if (smsGranted) {
                HorizontalDivider()
                Section("Advanced")
                var confirmFull by remember { mutableStateOf(false) }
                Hint("The app reads the last 6 months of SMS. Scan your whole inbox to bring in older transactions too. This can take a few minutes.")
                OutlinedButton(onClick = { confirmFull = true }, enabled = !busy) { Text("Scan all SMS from the beginning") }
                if (confirmFull) {
                    AlertDialog(
                        onDismissRequest = { confirmFull = false },
                        title = { Text("Scan all SMS?") },
                        text = { Text("Reads every message in your inbox, however old. Transactions already imported aren't added twice.") },
                        confirmButton = {
                            TextButton(onClick = { confirmFull = false; vm.scanWholeSmsInbox() }) { Text("Scan") }
                        },
                        dismissButton = { TextButton(onClick = { confirmFull = false }) { Text("Cancel") } },
                    )
                }
            }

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
    // The form shows until Gmail is connected, and again when Gmail rejects the saved password.
    var editing by remember { mutableStateOf(false) }
    val showForm = gmail.email.isBlank() || gmail.needsSignIn || editing

    GmailStatus(gmail)

    if (gmail.email.isNotBlank() && gmail.needsSignIn) {
        Text(
            "Gmail no longer accepts the saved app password (it may have been revoked). Create a new one and enter it below.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (showForm) {
        var address by remember(gmail.email) { mutableStateOf(gmail.email) }
        var password by remember { mutableStateOf("") }
        var visible by remember { mutableStateOf(false) }
        if (gmail.email.isBlank()) {
            Hint("Reads bank and card alert emails from your Gmail with an app password. The mailbox is opened read-only and emails are parsed on this phone only.")
        }
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Gmail address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().testTag("gmailAddress"),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("App password") },
            singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            trailingIcon = {
                TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") }
            },
            modifier = Modifier.fillMaxWidth().testTag("gmailPassword"),
        )
        Hint("Not your Gmail password: a 16-letter app password from your Google account (needs 2-Step Verification).")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    vm.connectGmail(address, password)
                    password = ""
                    editing = false
                },
                enabled = !busy && address.isNotBlank() && password.isNotBlank(),
            ) { Text("Connect") }
            TextButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/apppasswords")))
            }) { Text("Create an app password") }
        }
        if (editing) TextButton(onClick = { editing = false }) { Text("Cancel") }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::syncGmail, enabled = !busy) { Text("Check Gmail now") }
            TextButton(onClick = { editing = true }) { Text("Change password") }
        }
        Hint("New alerts are also fetched when you open the app and every couple of hours.")
    }
    if (gmail.email.isNotBlank()) {
        TextButton(onClick = vm::disconnectGmail) { Text("Disconnect Gmail") }
    }
}

/** Always-visible Gmail status: account, what's happening now, last check, last error. */
@Composable
private fun GmailStatus(gmail: MainViewModel.GmailUi) {
    Card(Modifier.fillMaxWidth().testTag("gmailStatus")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (gmail.email.isNotBlank()) "Connected: ${gmail.email}" else "Not connected",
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
internal fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
