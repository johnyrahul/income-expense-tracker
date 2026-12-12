package dev.expensetracker

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.expensetracker.security.AppLock
import dev.expensetracker.ui.LockScreen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.ui.AddScreen
import dev.expensetracker.ui.AskScreen
import dev.expensetracker.ui.VoiceEntryScreen
import dev.expensetracker.ui.DetailScreen
import dev.expensetracker.ui.MainViewModel
import dev.expensetracker.ui.ReviewScreen
import dev.expensetracker.ui.SettingsScreen
import dev.expensetracker.ui.AccountsScreen
import dev.expensetracker.ui.HomeTab
import dev.expensetracker.reminder.BudgetReminder
import dev.expensetracker.ui.HomeScreen
import dev.expensetracker.ui.CardBillsScreen
import dev.expensetracker.reminder.BillReminder
import dev.expensetracker.ui.theme.ExpenseTrackerTheme
import kotlinx.coroutines.flow.MutableStateFlow

/** A FragmentActivity so the app lock can show the system fingerprint / screen lock prompt. */
class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()
    /** Set when opened from the cash reminder notification. */
    private val openAddCash = MutableStateFlow(false)
    /** Set when "Speak" is tapped on the cash reminder. */
    private val openVoice = MutableStateFlow(false)
    /** Set when opened from a card bill reminder. */
    private val openBills = MutableStateFlow(false)
    /** Set when opened from a budget alert. */
    private val openBudget = MutableStateFlow(false)
    /** Set when "Open on phone" is tapped on the watch app (expensetracker://txn/<id>). */
    private val openTxn = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        AppLock.applyRecentsPreview(this, vm.settings.appLockEnabled)
        setContent {
            val themeMode by vm.themeMode.collectAsStateWithLifecycle()
            ExpenseTrackerTheme(themeMode) {
                val nav = rememberNavController()
                val addCash by openAddCash.collectAsStateWithLifecycle()
                LaunchedEffect(addCash) {
                    if (addCash) {
                        nav.navigate("add") { launchSingleTop = true }
                        openAddCash.value = false
                    }
                }
                val voice by openVoice.collectAsStateWithLifecycle()
                LaunchedEffect(voice) {
                    if (voice) {
                        nav.navigate("voice") { launchSingleTop = true }
                        openVoice.value = false
                    }
                }
                val budgetTab by openBudget.collectAsStateWithLifecycle()
                LaunchedEffect(budgetTab) {
                    if (budgetTab) {
                        nav.popBackStack("summary", inclusive = false)
                        vm.showTab(HomeTab.BUDGET)
                        openBudget.value = false
                    }
                }
                val bills by openBills.collectAsStateWithLifecycle()
                LaunchedEffect(bills) {
                    if (bills) {
                        nav.navigate("cardBills") { launchSingleTop = true }
                        openBills.value = false
                    }
                }
                val txnId by openTxn.collectAsStateWithLifecycle()
                LaunchedEffect(txnId) {
                    txnId?.let {
                        nav.navigate("txn/$it") { launchSingleTop = true }
                        openTxn.value = null
                    }
                }
                val locked by AppLock.locked.collectAsStateWithLifecycle()
                Box(Modifier.fillMaxSize()) {
                    // While locked the app stays underneath (keeping its place), hidden and not reachable.
                    Box(if (locked) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) {
                        AppNav(nav, vm)
                    }
                    if (locked) {
                        LockScreen { onError ->
                            if (!AppLock.canUse(this@MainActivity)) AppLock.unlock()
                            else AppLock.prompt(this@MainActivity, "Unlock Expense Tracker", onSuccess = AppLock::unlock, onError = onError)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppLock.onStart(this, vm.settings.appLockEnabled, vm.settings.appLockTimeoutSec)
    }

    override fun onStop() {
        super.onStop()
        AppLock.onStop(isChangingConfigurations)
    }

    override fun onResume() {
        super.onResume()
        vm.refreshGmailState()
        vm.syncGmailIfStale()
        vm.runSmartChecks()
    }

    private fun handleIntent(intent: Intent?) {
        val link = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && link?.scheme == "expensetracker" && link.host == "txn") {
            link.lastPathSegment?.toLongOrNull()?.let { openTxn.value = it }
            intent.data = null
        }
        if (intent?.getBooleanExtra(CashReminder.EXTRA_ADD_CASH, false) == true) {
            intent.removeExtra(CashReminder.EXTRA_ADD_CASH)
            openAddCash.value = true
        }
        if (intent?.getBooleanExtra(CashReminder.EXTRA_VOICE, false) == true) {
            intent.removeExtra(CashReminder.EXTRA_VOICE)
            openVoice.value = true
        }
        if (intent?.getBooleanExtra(BudgetReminder.EXTRA_OPEN_BUDGET, false) == true) {
            intent.removeExtra(BudgetReminder.EXTRA_OPEN_BUDGET)
            openBudget.value = true
        }
        if (intent?.getBooleanExtra(BillReminder.EXTRA_OPEN_BILLS, false) == true) {
            intent.removeExtra(BillReminder.EXTRA_OPEN_BILLS)
            openBills.value = true
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun AppNav(nav: NavHostController, vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) {
        message?.let {
            vm.messageShown()
            snackbar.showSnackbar(it)
        }
    }

    // Expose test tags as resource ids so the CI smoke test (uiautomator) can find elements.
    NavHost(
        navController = nav,
        startDestination = "summary",
        modifier = Modifier.semantics { testTagsAsResourceId = true },
    ) {
        composable("summary") {
            HomeScreen(
                vm = vm,
                snackbar = snackbar,
                onOpen = { nav.navigate("txn/$it") },
                onAdd = { nav.navigate("add") },
                onReview = { nav.navigate("review") },
                onSettings = { nav.navigate("settings") },
                onCardBills = { nav.navigate("cardBills") },
                onAsk = { nav.navigate("ask") },
            )
        }
        composable("cardBills") {
            CardBillsScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") })
        }
        composable("review") {
            ReviewScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") })
        }
        composable("txn/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            DetailScreen(vm, entry.arguments!!.getLong("id"), onBack = { nav.popBackStack() }, onEdit = { nav.navigate("edit/$it") })
        }
        composable("add") { AddScreen(vm, onDone = { nav.popBackStack() }, onVoice = { nav.navigate("voice") }) }
        composable("ask") { AskScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") }) }
        composable("voice") { VoiceEntryScreen(vm, onDone = { nav.popBackStack() }) }
        composable("edit/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            AddScreen(vm, onDone = { nav.popBackStack() }, editId = entry.arguments!!.getLong("id"))
        }
        composable("settings") {
            SettingsScreen(
                vm,
                snackbar,
                onBack = { nav.popBackStack() },
                onAccounts = { nav.navigate("accounts") },
            )
        }
        composable("accounts") { AccountsScreen(vm, onBack = { nav.popBackStack() }) }
    }
}
