package dev.expensetracker.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import dev.expensetracker.ui.theme.ThemeMode
import androidx.fragment.app.FragmentActivity
import dev.expensetracker.security.AppLock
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
fun SettingsScreen(
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onAccounts: () -> Unit,
) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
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

            Section("Appearance")
            AppearanceSection(vm)

            HorizontalDivider()
            Section("App lock")
            AppLockSection(vm)

            HorizontalDivider()
            Section("Gmail")
            GmailSection(vm, busy, context)

            HorizontalDivider()
            SmartSuggestionsSection(vm)

            HorizontalDivider()
            Section("Budget alerts")
            val budgetAlerts by vm.budgetAlerts.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Tell me when a category reaches 80% of its monthly limit, and when it goes over. Limits are set in the Budget tab.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(
                    checked = budgetAlerts,
                    onCheckedChange = {
                        vm.setBudgetAlerts(it)
                        if (it && Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    modifier = Modifier.testTag("budgetAlerts"),
                )
            }

            HorizontalDivider()
            Section("Card bill reminders")
            val billReminders by vm.billReminders.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Remind me 3 days before a card bill is due, and on the due day, if it isn't paid yet",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(
                    checked = billReminders,
                    onCheckedChange = {
                        vm.setBillReminders(it)
                        if (it && Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    modifier = Modifier.testTag("billReminders"),
                )
            }

            HorizontalDivider()
            Section("Daily cash reminder")
            ReminderSection(vm) {
                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            val unreviewed by vm.unreviewedAccounts.collectAsStateWithLifecycle()
            val found = accounts.filter { it.kind != AccountKinds.CASH }
            listOf(
                Triple("Bank accounts", "bank accounts", setOf(AccountKinds.BANK, AccountKinds.WALLET)),
                Triple("Credit cards", "cards", setOf(AccountKinds.CREDIT_CARD)),
            ).forEach { (title, noun, kinds) ->
                HorizontalDivider()
                Section(title)
                val mine = accounts.filter { it.ownership == Ownership.MINE && it.kind in kinds }
                val toConfirm = found.count { it.ownership == Ownership.UNKNOWN && it.kind in kinds }
                val notMine = found.count { it.ownership == Ownership.NOT_MINE && it.kind in kinds }
                if (mine.isEmpty()) {
                    Hint("You haven't marked any $noun as yours yet.")
                } else {
                    Card(Modifier.fillMaxWidth().testTag("settings_$noun")) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            mine.sortedWith(compareBy({ it.kind }, { it.name })).forEach { a ->
                                Text(
                                    a.name + if (a.isSavings) " · savings" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                val status = listOfNotNull(
                    "$toConfirm to confirm".takeIf { toConfirm > 0 },
                    "$notMine marked not mine".takeIf { notMine > 0 },
                )
                if (status.isNotEmpty()) Hint(status.joinToString(" · ").replaceFirstChar { it.uppercase() } + ".")
            }
            Hint("Found automatically from your bank emails. Mark which ones are yours, rename them, or merge duplicates. Ones marked not mine are left out of your totals.")
            OutlinedButton(onClick = onAccounts, modifier = Modifier.testTag("reviewAccounts")) {
                Text(if (unreviewed > 0) "Review accounts and cards ($unreviewed to confirm)" else "Manage accounts and cards (${found.size})")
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
private fun AppLockSection(vm: MainViewModel) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    val on by vm.appLock.collectAsStateWithLifecycle()
    val timeout by vm.appLockTimeout.collectAsStateWithLifecycle()
    var note by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Ask for your fingerprint, face or screen lock when opening the app",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = on,
            onCheckedChange = { turnOn ->
                note = null
                when {
                    !turnOn -> {
                        vm.setAppLock(false)
                        activity?.let { AppLock.applyRecentsPreview(it, false) }
                    }
                    !AppLock.canUse(context) -> note = "Set a screen lock (PIN, pattern or password) in your phone's settings first, then turn this on."
                    activity != null -> AppLock.prompt(
                        activity, "Turn on app lock",
                        onSuccess = {
                            vm.setAppLock(true)
                            AppLock.applyRecentsPreview(activity, true)
                        },
                        onError = { note = it },
                    )
                }
            },
            modifier = Modifier.testTag("appLock"),
        )
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("appLockNote")) }
    if (on) {
        Text("Lock again after leaving the app", style = MaterialTheme.typography.titleSmall)
        Column(Modifier.selectableGroup()) {
            AppLock.TIMEOUTS.forEach { (sec, label) ->
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = timeout == sec, onClick = { vm.setAppLockTimeout(sec) }, role = Role.RadioButton)
                        .padding(vertical = 6.dp)
                        .testTag("lockAfter$sec"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = timeout == sec, onClick = null)
                    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        Hint("While the lock is on, the app's preview is hidden in recent apps.")
    }
}

@Composable
private fun AppearanceSection(vm: MainViewModel) {
    val mode by vm.themeMode.collectAsStateWithLifecycle()
    Column(Modifier.selectableGroup()) {
        ThemeMode.entries.forEach { m ->
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected = mode == m, onClick = { vm.setThemeMode(m) }, role = Role.RadioButton)
                    .padding(vertical = 6.dp)
                    .testTag("theme${m.name.lowercase().replaceFirstChar { it.uppercase() }}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = mode == m, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(m.label, style = MaterialTheme.typography.bodyLarge)
                    if (m.hint.isNotEmpty()) Hint(m.hint)
                }
            }
        }
    }
}

@Composable
private fun GmailSection(vm: MainViewModel, busy: Boolean, context: android.content.Context) {
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    // The form for a new account, or for a new app password ("" = adding an account).
    var formFor by remember { mutableStateOf<String?>(null) }

    if (gmail.accounts.isEmpty()) {
        Hint("Reads bank and card alert emails from your Gmail with an app password. The mailbox is opened read-only and emails are parsed on this phone only. You can connect more than one Gmail account.")
    }
    // Progress before the sync knows which account it's on ("Connecting to Gmail…").
    if (gmail.syncing == null) GmailProgress(gmail)
    gmail.accounts.forEach { account ->
        GmailAccountCard(account, gmail)
        if (account.needsSignIn) {
            Text(
                "Gmail no longer accepts the saved app password for ${account.email} (it may have been revoked). Create a new one and enter it below.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (formFor == account.email || (account.needsSignIn && formFor == null)) {
            GmailForm(account.email, busy, context, onDone = { formFor = null }, vm = vm, fixedAddress = true)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!account.needsSignIn) {
                    TextButton(
                        onClick = { vm.syncGmailAccount(account.email) },
                        enabled = gmail.syncing != account.email && !gmail.isQueued(account.email),
                        modifier = Modifier.testTag("syncAccount"),
                    ) { Text("Sync now") }
                }
                TextButton(onClick = { formFor = account.email }) { Text("Change password") }
                TextButton(onClick = { vm.disconnectGmail(account.email) }) { Text("Disconnect") }
            }
        }
    }
    if (gmail.connectError.isNotBlank()) {
        Text(gmail.connectError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    if (gmail.accounts.isEmpty() || formFor == "") {
        GmailForm("", busy, context, onDone = { formFor = null }, vm = vm, fixedAddress = false, canCancel = gmail.accounts.isNotEmpty())
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (gmail.canSync && gmail.accounts.size > 1) OutlinedButton(onClick = vm::syncGmail, enabled = !busy) { Text("Sync all") }
            TextButton(onClick = { formFor = "" }, modifier = Modifier.testTag("addGmail")) { Text("Add another Gmail account") }
        }
        Hint("Gmail is checked when you open the app (if not checked in the last 10 minutes) and every 2 hours in the background. You can also tap the sync button on the home screen.")
    }
}

/** Address and app password, for a new account or a new password for [address]. */
@Composable
private fun GmailForm(
    address: String,
    busy: Boolean,
    context: android.content.Context,
    onDone: () -> Unit,
    vm: MainViewModel,
    fixedAddress: Boolean,
    canCancel: Boolean = fixedAddress,
) {
    var email by remember(address) { mutableStateOf(address) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = email,
        onValueChange = { email = it },
        label = { Text("Gmail address") },
        singleLine = true,
        enabled = !fixedAddress,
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
    Hint("Not your Gmail password: a 16-letter app password from that Google account (needs 2-Step Verification).")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = {
                vm.connectGmail(email, password)
                password = ""
                onDone()
            },
            enabled = !busy && email.isNotBlank() && password.isNotBlank(),
        ) { Text("Connect") }
        TextButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/apppasswords")))
        }) { Text("Create an app password") }
    }
    if (canCancel) TextButton(onClick = onDone) { Text("Cancel") }
}

/** What a running Gmail sync is doing, for all accounts or (with [account]) for that account. */
@Composable
private fun GmailProgress(gmail: MainViewModel.GmailUi, account: String? = null) {
    // Within an account's card the stage needs no "(address)".
    gmail.activity?.let { if (account == null) it else it.replace(" ($account)", "") }?.let {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("gmailProgress"))
        }
        if (gmail.total > 0) {
            LinearProgressIndicator(
                progress = { gmail.done.toFloat() / gmail.total },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** One account's status: address, last check, last error. */
@Composable
private fun GmailAccountCard(account: MainViewModel.GmailAccountUi, gmail: MainViewModel.GmailUi) {
    Card(Modifier.fillMaxWidth().testTag("gmailStatus")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Connected: ${account.email}", style = MaterialTheme.typography.bodyMedium)
            when {
                gmail.syncing == account.email -> GmailProgress(gmail, account.email)
                gmail.isQueued(account.email) -> Hint("Waiting to sync…")
            }
            if (account.lastCheckAt > 0) {
                Hint("Last check: ${formatWhen(account.lastCheckAt)}. Looked at ${account.lastScanned} emails, added ${account.lastAdded} transactions.")
            } else {
                Hint("Not checked yet.")
            }
            if (account.lastError.isNotBlank()) {
                Text(
                    "Last error (${formatWhen(account.lastErrorAt)}): ${account.lastError}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

internal fun formatWhen(millis: Long): String =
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

/** Settings › Smart suggestions: the toggle, and whether the phone's on-device model is ready. */
@Composable
private fun SmartSuggestionsSection(vm: MainViewModel) {
    val on by vm.smartSuggestions.collectAsStateWithLifecycle()
    val status by vm.aiStatus.collectAsStateWithLifecycle()
    val lastMillis by vm.aiLastMillis.collectAsStateWithLifecycle()
    val lastError by vm.aiLastError.collectAsStateWithLifecycle()
    val download by vm.aiDownload.collectAsStateWithLifecycle()
    val info by vm.aiModelInfo.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refreshAi() }
    Section("Smart suggestions (on-device AI)")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Uses the AI built into this phone (Gemini Nano) to spot offer emails that look like payments and to " +
                "suggest categories. It only suggests; you decide. Nothing leaves your phone.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.Switch(
            checked = on,
            onCheckedChange = { vm.setSmartSuggestions(it) },
            modifier = Modifier.testTag("smartSuggestions"),
        )
    }
    Text(
        "On-device AI: ${status.label}" + (lastMillis?.let { " · last answer took ${"%.1f".format(it / 1000.0)} s" } ?: ""),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("aiStatus"),
    )
    download?.let { d ->
        if (d.total > 0) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { (d.bytes.toFloat() / d.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("aiDownloadProgress"),
            )
            Text(
                "Downloaded ${formatBytes(d.bytes)} of ${formatBytes(d.total)} (${d.bytes * 100 / d.total}%)",
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            Text(
                if (d.bytes > 0) "Downloaded ${formatBytes(d.bytes)}…" else "Waiting for the phone to start the download…",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    info?.let { m ->
        val since = java.time.Instant.ofEpochMilli(m.since).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val sinceText = since.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy"))
        Text(
            "Model: ${m.name}" + (if (m.bytes > 0) " · ${formatBytes(m.bytes)}" else ""),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("aiModel"),
        )
        Text(
            if (m.previous.isNotBlank()) "Updated on $sinceText (was ${m.previous})" else "On this phone since $sinceText",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        "Android keeps the model up to date by itself (through Google's AICore app). When it changes, the new model and the date show here.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    lastError?.let {
        Text("Last AI error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (status == dev.expensetracker.ai.AiStatus.DOWNLOADABLE) {
        androidx.compose.material3.OutlinedButton(onClick = { vm.downloadAiModel() }) { Text("Download the AI model") }
    }
}

/** "1.2 GB", "350 MB" (decimal units, as Android's storage screens show them). */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.2f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}
