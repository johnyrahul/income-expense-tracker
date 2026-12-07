package dev.expensetracker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import dev.expensetracker.ui.DetailScreen
import dev.expensetracker.ui.MainViewModel
import dev.expensetracker.ui.OverviewList
import dev.expensetracker.ui.OverviewListScreen
import dev.expensetracker.ui.ReviewScreen
import dev.expensetracker.ui.SettingsScreen
import dev.expensetracker.ui.AccountsScreen
import dev.expensetracker.ui.BudgetScreen
import dev.expensetracker.ui.CompareScreen
import dev.expensetracker.ui.SummaryScreen
import dev.expensetracker.ui.theme.ExpenseTrackerTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    /** Set when opened from the cash reminder notification. */
    private val openAddCash = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            ExpenseTrackerTheme {
                val nav = rememberNavController()
                val addCash by openAddCash.collectAsStateWithLifecycle()
                LaunchedEffect(addCash) {
                    if (addCash) {
                        nav.navigate("add") { launchSingleTop = true }
                        openAddCash.value = false
                    }
                }
                AppNav(nav, vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.refreshGmailState()
        vm.syncGmailIfStale()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(CashReminder.EXTRA_ADD_CASH, false) == true) {
            intent.removeExtra(CashReminder.EXTRA_ADD_CASH)
            openAddCash.value = true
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
            SummaryScreen(
                vm = vm,
                snackbar = snackbar,
                onOpen = { nav.navigate("txn/$it") },
                onAdd = { nav.navigate("add") },
                onReview = { nav.navigate("review") },
                onSettings = { nav.navigate("settings") },
                onAccounts = { nav.navigate("accounts") },
                onBudget = { nav.navigate("budget") },
                onOverviewList = { nav.navigate("list/${it.name}") },
            )
        }
        composable("review") {
            ReviewScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") })
        }
        composable("txn/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            DetailScreen(vm, entry.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
        }
        composable("add") { AddScreen(vm, onDone = { nav.popBackStack() }) }
        composable("settings") {
            SettingsScreen(
                vm,
                snackbar,
                onBack = { nav.popBackStack() },
                onAccounts = { nav.navigate("accounts") },
                onCompare = { nav.navigate("compare") },
            )
        }
        composable("accounts") { AccountsScreen(vm, onBack = { nav.popBackStack() }) }
        composable("budget") { BudgetScreen(vm, onBack = { nav.popBackStack() }) }
        composable("compare") { CompareScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") }) }
        composable("list/{kind}") { entry ->
            val kind = runCatching { OverviewList.valueOf(entry.arguments?.getString("kind").orEmpty()) }
                .getOrDefault(OverviewList.SPENT)
            OverviewListScreen(vm, kind, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("txn/$it") })
        }
    }
}
