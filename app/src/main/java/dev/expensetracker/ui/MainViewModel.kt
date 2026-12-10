package dev.expensetracker.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.ai.AiStatus
import dev.expensetracker.ai.OnDeviceModel
import dev.expensetracker.ai.SmartChecker
import dev.expensetracker.data.AiCheck
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.Ownership
import dev.expensetracker.data.Sources
import dev.expensetracker.data.Txn
import dev.expensetracker.data.TxnWithAccount
import dev.expensetracker.parser.Bucket
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.parser.MonthOverview
import dev.expensetracker.parser.OverviewEntry
import dev.expensetracker.parser.OverviewTotals
import dev.expensetracker.parser.CsvCodec
import dev.expensetracker.reminder.CashReminder
import dev.expensetracker.sync.GmailImporter
import dev.expensetracker.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

data class CategoryTotal(val category: String, val totalPaise: Long)

data class MonthSummary(
    val month: YearMonth,
    val incomePaise: Long = 0,
    val expensePaise: Long = 0,
    val byCategory: List<CategoryTotal> = emptyList(),
    val transactions: List<TxnWithAccount> = emptyList(),
) {
    val netPaise get() = incomePaise - expensePaise
}

/** What the landing screen's cards show for a month. */
data class Overview(
    val month: YearMonth,
    val totals: OverviewTotals = OverviewTotals(),
    val incomeChange: Int? = null,
    val spentChange: Int? = null,
    val investedChange: Int? = null,
    val leftOverChange: Int? = null,
    /** Day of the month salary usually arrives; set only while this month's hasn't arrived. */
    val salaryDueDay: Int? = null,
    /** The month the changes compare with. */
    val previous: YearMonth = month.minusMonths(1),
    /** This month's transactions (own accounts, account filter applied) by bucket. */
    val buckets: Map<Long, Bucket> = emptyMap(),
    val transactions: List<TxnWithAccount> = emptyList(),
) {
    fun list(kind: OverviewList): List<TxnWithAccount> = transactions.filter { buckets[it.txn.id] in kind.buckets }

    /** Spent per credit card and bank account (the Overview's "Spent by card & account"). */
    val spentByAccount: SpendByAccount by lazy { LabelTotals.spent(list(OverviewList.SPENT)) }

    /** Invested per platform (the Overview's "Invested by platform"). */
    val investedByPlatform: List<LabelTotal> by lazy { LabelTotals.invested(list(OverviewList.INVESTED)) }
}

/** The bottom tabs of the main screen. */
enum class HomeTab { OVERVIEW, CATEGORIES, TRANSACTIONS, BUDGET }

/** The filter chips of the Transactions tab. */
enum class TxnFilter(val label: String, val tag: String) {
    ALL("All", "chipAll"),
    INCOME("Income", "chipIncome"),
    SPENT("Spent", "chipSpent"),
    INVESTED("Invested", "chipInvested"),
    TRANSFERS("Transfers & card bills", "chipTransfers"),
    REVIEW("Needs review", "chipReview"),
}

/** What the Transactions tab shows: the filtered list, newest first, with its count and totals. */
data class TxnListView(
    val filter: TxnFilter = TxnFilter.ALL,
    val category: String? = null,
    val query: String = "",
    /** Spent only: credit cards, bank accounts or all. */
    val paidWith: PaidWith = PaidWith.ALL,
    /** Only this card or account (opened from the Overview's breakdown). */
    val account: LabelTotal? = null,
    /** Invested only: only this platform (opened from the Overview's breakdown). */
    val platform: String? = null,
    val items: List<TxnWithAccount> = emptyList(),
    /** Money out and in among [items] (for Spent: net of refunds, as on the Spent card). */
    val outPaise: Long = 0,
    val inPaise: Long = 0,
)

/** The Transactions tab's card / account / platform filters. */
data class TxnLabelFilter(
    val paidWith: PaidWith = PaidWith.ALL,
    val account: LabelTotal? = null,
    val platform: String? = null,
)

/** The transaction lists that the overview cards open. */
enum class OverviewList(val title: String, val buckets: Set<Bucket>) {
    INCOME("Income", setOf(Bucket.INCOME)),
    SPENT("Spent", setOf(Bucket.SPENT, Bucket.REFUND)),
    INVESTED("Invested", setOf(Bucket.INVESTED)),
    MOVED("Transfers, lending & other money in", setOf(Bucket.MOVED)),
    CARD_BILLS("Card bills paid", setOf(Bucket.CARD_BILL)),
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ExpenseTrackerApp
    private val repo = app.repository
    val settings = app.settings

    init {
        // When any sync ends (also a background one), show its new counts and time.
        viewModelScope.launch {
            var running = false
            GmailImporter.progress.collect { p ->
                if (running && p == null) gmailSyncEnded()
                running = p != null
            }
        }
        loadCustomCategories()
    }

    // ---- Appearance and the main screen's tabs ----

    private val _themeMode = MutableStateFlow(
        dev.expensetracker.ui.theme.ThemeMode.entries.getOrElse(settings.themeMode) { dev.expensetracker.ui.theme.ThemeMode.SYSTEM },
    )
    val themeMode: StateFlow<dev.expensetracker.ui.theme.ThemeMode> = _themeMode.asStateFlow()
    fun setThemeMode(mode: dev.expensetracker.ui.theme.ThemeMode) {
        settings.themeMode = mode.ordinal
        _themeMode.value = mode
    }

    private val _tab = MutableStateFlow(HomeTab.OVERVIEW)
    val tab: StateFlow<HomeTab> = _tab.asStateFlow()
    fun showTab(tab: HomeTab) { _tab.value = tab }

    private val _txnFilter = MutableStateFlow(TxnFilter.ALL)
    private val _txnCategory = MutableStateFlow<String?>(null)
    private val _txnQuery = MutableStateFlow("")
    private val _txnLabel = MutableStateFlow(TxnLabelFilter())
    fun setTxnFilter(filter: TxnFilter) {
        _txnFilter.value = filter
        _txnLabel.value = TxnLabelFilter()
    }
    fun setPaidWith(paidWith: PaidWith) { _txnLabel.value = _txnLabel.value.copy(paidWith = paidWith, account = null) }
    fun clearTxnAccount() { _txnLabel.value = _txnLabel.value.copy(account = null) }
    fun clearTxnPlatform() { _txnLabel.value = _txnLabel.value.copy(platform = null) }

    /** Opens Spent for one card or account from the Overview's breakdown. */
    fun openSpentFor(line: LabelTotal) {
        openTransactions(TxnFilter.SPENT)
        _txnLabel.value = TxnLabelFilter(account = line)
    }

    /** Opens Spent for all credit cards or all bank accounts. */
    fun openSpentPaidWith(paidWith: PaidWith) {
        openTransactions(TxnFilter.SPENT)
        _txnLabel.value = TxnLabelFilter(paidWith = paidWith)
    }

    /** Opens Invested for one platform from the Overview's breakdown. */
    fun openInvestedOn(platform: String) {
        openTransactions(TxnFilter.INVESTED)
        _txnLabel.value = TxnLabelFilter(platform = platform)
    }
    fun setTxnCategory(category: String?) { _txnCategory.value = category }
    fun setTxnQuery(query: String) { _txnQuery.value = query }

    /** Opens the Transactions tab with [filter] selected (and only [category], if given). */
    fun openTransactions(filter: TxnFilter, category: String? = null) {
        _txnFilter.value = filter
        _txnCategory.value = category
        _txnQuery.value = ""
        _txnLabel.value = TxnLabelFilter()
        _tab.value = HomeTab.TRANSACTIONS
    }

    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    /** null = all accounts. */
    private val _accountFilter = MutableStateFlow<Long?>(null)
    val accountFilter: StateFlow<Long?> = _accountFilter.asStateFlow()

    val accounts: StateFlow<List<Account>> = repo.allAccounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val summary: StateFlow<MonthSummary> = combine(
        _month.flatMapLatest { m -> repo.month(m) },
        _month,
        _accountFilter,
    ) { list, m, accountId ->
        // Accounts the user marked "not mine" are left out everywhere.
        val own = list.filter { it.account?.ownership != Ownership.NOT_MINE }
        val filtered = if (accountId == null) own else own.filter { it.txn.accountId == accountId }
        // Card bill payments and self transfers move money between your own accounts: not income or spend.
        val counted = filtered.filter {
            it.txn.category !in Categorizer.NON_SPEND_CATEGORIES &&
                !(!it.txn.isIncome && it.txn.category == MonthOverview.INVESTMENTS)
        }
        MonthSummary(
            month = m,
            incomePaise = counted.filter { it.txn.isIncome }.sumOf { it.txn.amountPaise },
            expensePaise = counted.filter { !it.txn.isIncome }.sumOf { it.txn.amountPaise },
            byCategory = counted.filter { !it.txn.isIncome }
                .groupBy { it.txn.category }
                .map { (c, items) -> CategoryTotal(c, items.sumOf { it.txn.amountPaise }) }
                .sortedByDescending { it.totalPaise },
            transactions = filtered,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MonthSummary(YearMonth.now()))

    /**
     * The landing-screen overview: income, spending (without investments, net of refunds),
     * invested and left over, each with its change from last month, plus the salary hint.
     */
    val overview: StateFlow<Overview> = combine(
        _month.flatMapLatest { m -> repo.months(m.minusMonths(6), m.plusMonths(1)) },
        _month,
        _accountFilter,
        repo.allAccounts,
    ) { list, m, accountId, allAccounts ->
        val zone = java.time.ZoneId.systemDefault()
        val savings = allAccounts.filter { it.isSavings && it.ownership != Ownership.NOT_MINE }
        val allOwn = list.filter { it.account?.ownership != Ownership.NOT_MINE }
        val own = allOwn.filter { accountId == null || it.txn.accountId == accountId }
        val allEntries = allOwn.associate { it.txn.id to it.toEntry(savings) }
        val entries = own.associate { it.txn.id to allEntries.getValue(it.txn.id) }
        fun monthOf(t: TxnWithAccount) = YearMonth.from(t.txn.timestamp.toLocalDate())
        val current = own.filter { monthOf(it) == m }
        val currentEntries = current.map { entries.getValue(it.txn.id) }
        val previousEntries = own.filter { monthOf(it) == m.minusMonths(1) }.map { entries.getValue(it.txn.id) }
        val history = entries.values.toList()
        // Payments into savings accounts (e.g. Sukanya) are investments even when the deposit
        // alert never came: learned from the months where both alerts did (from every account,
        // since the deposit lands in another account than the one the payment left).
        val savingsPayees = MonthOverview.savingsPayees(allEntries.values.toList(), zone)
        val buckets = MonthOverview.buckets(currentEntries, savingsPayees)
        val totals = MonthOverview.totals(currentEntries, buckets)
        val previousWindow = MonthOverview.comparisonWindow(previousEntries, m, java.time.LocalDate.now(zone), zone)
        val before = MonthOverview.totals(previousWindow, MonthOverview.buckets(previousWindow, savingsPayees))
        val salaryIds = MonthOverview.salaryIds(history, zone)
        val salaryPending = m == YearMonth.now() && salaryIds.isNotEmpty() && current.none { it.txn.id in salaryIds }
        val salaryDay = if (salaryPending) {
            MonthOverview.usualSalaryDay(history.filter { YearMonth.from(MonthOverview.dayOf(it, zone)) != m }, zone)
        } else {
            null
        }
        Overview(
            month = m,
            totals = totals,
            // A month without its salary yet would show a meaningless drop in income.
            incomeChange = if (salaryPending) null else MonthOverview.percentChange(totals.incomePaise, before.incomePaise),
            spentChange = MonthOverview.percentChange(totals.spentPaise, before.spentPaise),
            investedChange = MonthOverview.percentChange(totals.investedPaise, before.investedPaise),
            leftOverChange = if (salaryPending) null else MonthOverview.percentChange(totals.leftOverPaise, before.leftOverPaise),
            salaryDueDay = salaryDay,
            buckets = buckets,
            transactions = current,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Overview(YearMonth.now()))

    /** The review queue for the selected month (and account filter), newest first. Earlier months stay out. */
    val needsReview: StateFlow<List<TxnWithAccount>> = combine(overview, _month.flatMapLatest { repo.heldIn(it) }) { o, held ->
        // Likely offers the AI held back come first: they are left out of the totals until answered.
        held + o.transactions.filter { it.txn.needsReview }.sortedByDescending { it.txn.timestamp }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val reviewCount: StateFlow<Int> = needsReview
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** The Transactions tab's list: the selected month's filtered rows. */
    val transactions: StateFlow<TxnListView> = combine(
        combine(overview, needsReview) { o, review -> o to review },
        combine(_txnFilter, _txnLabel) { f, l -> f to l },
        _txnCategory,
        _txnQuery,
    ) { (o, review), (filter, label), category, query ->
        val base = when (filter) {
            TxnFilter.ALL -> o.transactions
            TxnFilter.INCOME -> o.list(OverviewList.INCOME)
            TxnFilter.SPENT -> o.list(OverviewList.SPENT)
            TxnFilter.INVESTED -> o.list(OverviewList.INVESTED)
            TxnFilter.TRANSFERS -> o.list(OverviewList.MOVED) + o.list(OverviewList.CARD_BILLS)
            // Only the selected month's items, like the banner's count.
            TxnFilter.REVIEW -> review
        }
        val q = query.trim()
        val spent = filter == TxnFilter.SPENT
        val paidWith = if (spent) label.paidWith else PaidWith.ALL
        val account = label.account.takeIf { spent }
        val platform = label.platform.takeIf { filter == TxnFilter.INVESTED }
        val items = base
            .filter { paidWith.matches(it.account) }
            .filter { account == null || it.account?.id == account.accountId }
            .filter { platform == null || LabelTotals.platformOf(it) == platform }
            .filter { category == null || it.txn.category == category }
            .filter { q.isEmpty() || matches(it, q) }
            .sortedByDescending { it.txn.timestamp }
        val plain = category == null && q.isEmpty()
        val byLabel = paidWith != PaidWith.ALL || account != null
        TxnListView(
            filter = filter,
            category = category,
            query = query,
            paidWith = paidWith,
            account = account,
            platform = platform,
            items = items,
            outPaise = when {
                // Net of refunds, like the Spent card and the Overview's per-card lines.
                spent && plain && !byLabel -> o.totals.spentPaise
                spent && plain -> LabelTotals.netSpent(items)
                else -> items.filter { !it.txn.isIncome }.sumOf { it.txn.amountPaise }
            },
            inPaise = if (filter == TxnFilter.SPENT) 0 else items.filter { it.txn.isIncome }.sumOf { it.txn.amountPaise },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TxnListView())

    /** Search: payee, category, note, account or amount ("250", "1,499" or "1499.00"). */
    private fun matches(t: TxnWithAccount, q: String): Boolean {
        val digits = q.replace(",", "").removePrefix("₹").removePrefix("Rs.").trim()
        if (digits.isNotEmpty() && digits.all { it.isDigit() || it == '.' }) {
            val rupees = t.txn.amountPaise / 100.0
            val asText = if (t.txn.amountPaise % 100 == 0L) (t.txn.amountPaise / 100).toString() else "%.2f".format(rupees)
            if (asText.startsWith(digits) || "%.2f".format(rupees) == digits) return true
        }
        return listOf(t.txn.merchant, t.txn.category, t.txn.note, t.account?.name.orEmpty())
            .any { it.contains(q, ignoreCase = true) }
    }

    private fun TxnWithAccount.toEntry(savings: List<Account>) = OverviewEntry(
        id = txn.id,
        amountPaise = txn.amountPaise,
        isIncome = txn.isIncome,
        timestamp = txn.timestamp,
        category = txn.category,
        merchant = txn.merchant,
        intoSavings = account?.isSavings == true,
        userSet = txn.userSet,
        toSavings = !txn.isIncome && account?.isSavings != true &&
            savings.any { it.id != txn.accountId && MonthOverview.namesAccount(txn.rawText, it.last4) },
    )

    // ---- Credit card bills ----

    /** Every card statement with what was paid towards it, newest first. */
    val cardBills: StateFlow<List<dev.expensetracker.data.CardBill>> = combine(
        repo.allStatements,
        repo.observeCardPayments(System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(dev.expensetracker.data.CardBillBuilder.PAYMENT_LOOKBACK_DAYS)),
        repo.allAccounts,
    ) { statements, payments, accounts ->
        dev.expensetracker.data.CardBillBuilder.build(statements, payments, accounts, java.time.LocalDate.now())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The selected month's bills (by due date, or statement date when the due date is unknown). */
    val monthBills: StateFlow<List<dev.expensetracker.data.CardBill>> = combine(cardBills, _month) { bills, m ->
        bills.filter { YearMonth.from(it.dueDate ?: it.statementDate) == m }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun setBillPaid(id: Long, paid: Boolean) = viewModelScope.launch { repo.setStatementPaid(id, paid) }
    fun setBillTotal(id: Long, paise: Long?) = viewModelScope.launch { repo.setStatementTotal(id, paise) }

    private val _billReminders = MutableStateFlow(settings.billRemindersEnabled)
    val billReminders: StateFlow<Boolean> = _billReminders.asStateFlow()
    fun setBillReminders(on: Boolean) {
        settings.billRemindersEnabled = on
        _billReminders.value = on
    }

    private val _appLock = MutableStateFlow(settings.appLockEnabled)
    val appLock: StateFlow<Boolean> = _appLock.asStateFlow()
    fun setAppLock(on: Boolean) {
        settings.appLockEnabled = on
        _appLock.value = on
    }
    private val _appLockTimeout = MutableStateFlow(settings.appLockTimeoutSec)
    val appLockTimeout: StateFlow<Int> = _appLockTimeout.asStateFlow()
    fun setAppLockTimeout(sec: Int) {
        settings.appLockTimeoutSec = sec
        _appLockTimeout.value = sec
    }

    // ---- Budgets ----

    val budget: StateFlow<BudgetMonth> = combine(
        _month.flatMapLatest { m -> repo.month(m) },
        _month,
        repo.budgets,
    ) { list, m, budgets -> Budgets.month(m, list, budgets) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, BudgetMonth(YearMonth.now()))

    /** The six months up to the selected one, oldest first, for the budget history. */
    val budgetHistory: StateFlow<List<BudgetMonth>> = combine(
        _month.flatMapLatest { m -> repo.months(m.minusMonths(5), m.plusMonths(1)) },
        _month,
        repo.budgets,
    ) { list, m, budgets ->
        Budgets.months((5 downTo 0).map { m.minusMonths(it.toLong()) }, list, budgets)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The Budget tab's view: this month, or the last 6 months. */
    private val _budgetHistoryView = MutableStateFlow(false)
    val budgetHistoryView: StateFlow<Boolean> = _budgetHistoryView.asStateFlow()
    fun showBudgetHistory(on: Boolean) { _budgetHistoryView.value = on }

    /** A cell of the history table: that month's spending in that category. */
    fun openBudgetCell(category: String, month: YearMonth) {
        showMonth(month)
        openTransactions(TxnFilter.SPENT, category)
    }

    private val _budgetAlerts = MutableStateFlow(settings.budgetAlertsEnabled)
    val budgetAlerts: StateFlow<Boolean> = _budgetAlerts.asStateFlow()
    fun setBudgetAlerts(on: Boolean) {
        settings.budgetAlertsEnabled = on
        _budgetAlerts.value = on
    }

    fun setBudget(category: String, amountPaise: Long, onlyThisMonth: Boolean) = viewModelScope.launch {
        repo.setBudget(category, amountPaise, if (onlyThisMonth) _month.value else null)
        // An every-month limit set while viewing a month replaces that month's own limit.
        if (!onlyThisMonth) repo.deleteBudget(category, _month.value)
    }

    fun deleteBudget(line: BudgetLine) = viewModelScope.launch {
        repo.deleteBudget(line.category, if (line.oneMonthOnly) _month.value else null)
    }

    fun showMonth(month: YearMonth) { if (month <= YearMonth.now()) _month.value = month }

    private val _message = MutableStateFlow<String?>(null)
    /** One-off status text shown in a snackbar. */
    val message: StateFlow<String?> = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun previousMonth() { _month.value = _month.value.minusMonths(1) }
    fun nextMonth() { if (_month.value < YearMonth.now()) _month.value = _month.value.plusMonths(1) }
    fun setAccountFilter(id: Long?) { _accountFilter.value = id }

    fun observe(id: Long) = repo.observe(id)
    fun observeMatchedEmailText(id: Long) = repo.observeMatchedEmailText(id)

    fun setCategory(id: Long, category: String, remember: Boolean) = viewModelScope.launch {
        repo.setCategory(id, category, remember)
    }

    /**
     * Confirms a reviewed transaction. [description] (what it was for) is kept as the note; with
     * [saveAsCategory] it also becomes a new category of the user's own and is used for this one.
     */
    fun confirmReview(txn: Txn, category: String, remember: Boolean, description: String, saveAsCategory: Boolean) =
        viewModelScope.launch {
            val text = description.trim()
            val chosen = if (saveAsCategory && text.isNotEmpty()) {
                settings.addCustomCategory(txn.isIncome, text)
                loadCustomCategories()
                text
            } else {
                category
            }
            if (text.isNotEmpty() && text != txn.note) repo.update(txn.copy(note = text))
            repo.setCategory(txn.id, chosen, remember)
        }

    private fun loadCustomCategories() {
        CustomCategories.expense.apply { clear(); addAll(settings.customCategories(false)) }
        CustomCategories.income.apply { clear(); addAll(settings.customCategories(true)) }
    }

    fun saveNote(txn: Txn, note: String) = viewModelScope.launch { repo.update(txn.copy(note = note)) }
    fun renameMerchant(txn: Txn, name: String) = viewModelScope.launch { repo.renameMerchant(txn, name) }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id) }
    fun renameAccount(account: Account, name: String) = viewModelScope.launch { repo.renameAccount(account, name) }

    /** Transactions per account id, for the accounts list. */
    val accountCounts: StateFlow<Map<Long?, Int>> = repo.countsByAccount
        .map { list -> list.associate { it.accountId to it.n } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Saves the edit-account dialog: name and savings flag, one after the other. */
    fun editAccount(account: Account, name: String, savings: Boolean, defaultCategory: String? = account.defaultCategory) = runBusy {
        if (name.isNotBlank() && name != account.name) repo.renameAccount(account, name)
        if (defaultCategory != account.defaultCategory) {
            repo.setDefaultCategory(account, defaultCategory)
            _message.value = defaultCategory?.let { "Every spend on ${account.name} is now $it" }
                ?: "Spends on ${account.name} are categorised one by one again"
        }
        if (savings == account.isSavings) return@runBusy
        repo.setSavings(account, savings)
        _message.value = if (savings) {
            "${account.name} is a savings account: deposits into it now count as transfers, not income or spending"
        } else {
            "${account.name} is a regular account again. Recategorize old deposits from the transaction screen if needed."
        }
    }

    /** Accounts found in messages that the user hasn't marked mine / not mine yet. */
    val unreviewedAccounts: StateFlow<Int> = repo.allAccounts
        .map { list -> list.count { it.ownership == Ownership.UNKNOWN && it.kind != AccountKinds.CASH } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Latest message per account id, so the user can recognise it. */
    val accountSamples: StateFlow<Map<Long, String>> = repo.accountSamples
        .map { list -> list.associate { it.accountId to it.rawText } }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyMap())

    fun setOwnership(account: Account, ownership: Int) = viewModelScope.launch {
        repo.setOwnership(account, ownership)
        if (ownership == Ownership.NOT_MINE && _accountFilter.value == account.id) _accountFilter.value = null
    }

    fun mergeAccounts(from: Account, into: Account) = runBusy {
        repo.mergeAccounts(from, into)
        if (_accountFilter.value == from.id) _accountFilter.value = into.id
        _message.value = "Merged ${from.name} into ${into.name}"
    }

    fun updateManual(txn: Txn, amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String, accountId: Long?, timestamp: Long) =
        viewModelScope.launch { repo.updateManual(txn, amountPaise, isIncome, category, merchant, note, accountId, timestamp) }

    fun addManual(amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String, accountId: Long?, timestamp: Long) =
        viewModelScope.launch { repo.addManual(amountPaise, isIncome, category, merchant, note, accountId, timestamp) }

    /** One connected Gmail account, as Settings shows it. */
    data class GmailAccountUi(
        val email: String,
        val needsSignIn: Boolean,
        val lastCheckAt: Long,
        val lastAdded: Int,
        val lastScanned: Int,
        val lastError: String,
        val lastErrorAt: Long,
    )

    data class GmailUi(
        val accounts: List<GmailAccountUi>,
        /** A sign-in error not tied to a connected account (e.g. adding one failed). */
        val connectError: String = "",
        /** What is happening right now ("Signing in…", "Fetching emails…"), or null. */
        val activity: String? = null,
        /** Emails done and total while a sync is reading them (total 0 when not known). */
        val done: Int = 0,
        val total: Int = 0,
        /** The account the running sync is reading, or null. */
        val syncing: String? = null,
        /** Accounts waiting to be synced. */
        val queued: Set<String> = emptySet(),
    ) {
        /** Whether [address] is waiting for a sync that hasn't reached it yet. */
        fun isQueued(address: String) = address != syncing && address in queued

        /** Some account can be synced (connected, password not rejected). */
        val canSync: Boolean get() = accounts.any { !it.needsSignIn }
        /** Gmail rejected some account's saved app password. */
        val anyNeedsSignIn: Boolean get() = accounts.any { it.needsSignIn }
        /** The most recent check of any account, 0 when never checked. */
        val lastCheckAt: Long get() = accounts.maxOfOrNull { it.lastCheckAt } ?: 0
    }

    private var connectError = ""

    private fun gmailSnapshot(activity: String? = null) = GmailUi(
        accounts = settings.gmailAccounts.map { address ->
            val a = settings.gmail(address)
            GmailAccountUi(
                email = address,
                needsSignIn = a.needsSignIn,
                lastCheckAt = a.lastCheckAt,
                lastAdded = a.lastAdded,
                lastScanned = a.lastScanned,
                lastError = a.lastError,
                lastErrorAt = a.lastErrorAt,
            )
        },
        connectError = connectError,
        activity = activity,
    )
    private val _gmail = MutableStateFlow(gmailSnapshot())
    /** Gmail status, with the live progress of any running sync (including background ones). */
    val gmail: StateFlow<GmailUi> = combine(_gmail, GmailImporter.progress, GmailImporter.queued) { g, p, q ->
        val withQueue = g.copy(queued = if (p == null) emptySet() else q)
        if (p == null) withQueue else withQueue.copy(activity = progressText(p), done = p.done, total = p.total, syncing = p.account)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _gmail.value)

    private fun progressText(p: GmailImporter.Progress): String =
        if (p.total > 0) "${p.stage}: ${"%,d".format(p.done)} of ${"%,d".format(p.total)}" else p.stage
    fun refreshGmailState(activity: String? = null) { _gmail.value = gmailSnapshot(activity) }

    private fun gmailFailed(message: String) {
        connectError = message
        refreshGmailState()
        _message.value = message
    }

    /**
     * Connects a Gmail account (a new one, or one whose app password changed) with an app
     * password: checks the login first, and only then saves the address and (encrypted) password
     * and fetches alerts. Several accounts can be connected; each is read in turn.
     */
    fun connectGmail(address: String, appPassword: String) = runBusy {
        val email = address.trim()
        if (email.isBlank() || appPassword.isBlank()) {
            gmailFailed("Enter your Gmail address and an app password.")
            return@runBusy
        }
        refreshGmailState("Logging in to $email…")
        app.gmailImporter.testLogin(email, appPassword)?.let {
            gmailFailed(it)
            return@runBusy
        }
        // A new mailbox reads its whole lookback window (its scan state starts empty).
        val existing = settings.gmailAccounts.firstOrNull { it.equals(email, ignoreCase = true) }
        val account = settings.gmail(existing ?: email)
        if (existing == null) settings.addGmailAccount(email)
        account.appPassword = appPassword
        account.needsSignIn = false
        account.clearError()
        connectError = ""
        refreshGmailState()
        _message.value = "Connected ${account.address}. Fetching bank alerts…"
        startGmailSync(announce = false, address = account.address)
    }

    fun disconnectGmail(address: String) {
        settings.removeGmailAccount(address)
        if (!settings.gmailConnected) settings.lastEmailCheckAt = 0
        refreshGmailState()
        _message.value = "$address disconnected and its app password removed from this phone. You can also delete it at myaccount.google.com/apppasswords."
    }

    /**
     * Gmail syncs run as WorkManager jobs (see SyncWorker), so they keep their network access if
     * the screen turns off. Progress comes from GmailImporter.progress; when it ends, the status
     * is refreshed and, for a sync the user asked for, the result is shown.
     */
    fun syncGmail() = startGmailSync(announce = true)

    /** Syncs one account now (after the account being read, if a sync is running). */
    fun syncGmailAccount(address: String) = startGmailSync(announce = true, address = address)

    /** Fetches new alerts when the app opens, if Gmail wasn't checked in the last 10 minutes. */
    fun syncGmailIfStale() {
        if (!settings.gmailCanSync) return
        if (System.currentTimeMillis() - settings.lastEmailCheckAt < 10 * 60 * 1000L) return
        startGmailSync(announce = false)
    }

    private var announceSync = false

    private fun startGmailSync(announce: Boolean, address: String? = null) {
        if (!settings.gmailConnected) return
        GmailImporter.request(if (address == null) settings.gmailAccounts else listOf(address))
        announceSync = announceSync || announce
        if (GmailImporter.progress.value == null) refreshGmailState("Waiting for the network…")
        SyncWorker.runNow(app)
    }

    private fun gmailSyncEnded() {
        refreshGmailState()
        runSmartChecks()
        if (announceSync) {
            announceSync = false
            GmailImporter.lastSyncResult?.let { r ->
                _message.value = r.error
                    ?: if (r.scanned == 0) "No new bank emails" else "Checked ${r.scanned} emails, added ${r.added} transactions"
            }
        }
    }

    // ---- Smart suggestions (on-device AI) ----

    private val checker = SmartChecker(repo, settings)
    val aiStatus: StateFlow<AiStatus> = OnDeviceModel.status
    val aiLastMillis: StateFlow<Long?> = OnDeviceModel.lastMillis
    val aiLastError: StateFlow<String?> = OnDeviceModel.lastError
    val aiDownload: StateFlow<OnDeviceModel.Download?> = OnDeviceModel.download
    val aiModelInfo: StateFlow<OnDeviceModel.ModelInfo?> = OnDeviceModel.info

    /** Settings › Smart suggestions opened: re-check the model, and follow a download already running. */
    fun refreshAi() = viewModelScope.launch {
        if (OnDeviceModel.refresh() == AiStatus.DOWNLOADING) OnDeviceModel.download()
    }
    private val _smartSuggestions = MutableStateFlow(settings.smartSuggestionsEnabled)
    val smartSuggestions: StateFlow<Boolean> = _smartSuggestions.asStateFlow()
    fun setSmartSuggestions(on: Boolean) {
        settings.smartSuggestionsEnabled = on
        _smartSuggestions.value = on
        if (on) runSmartChecks()
    }

    /** Open AI suggestions by transaction id (held offers and category hints). */
    val aiChecks: StateFlow<Map<Long, AiCheck>> = repo.openAiChecks.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    fun observeAiCheck(id: Long) = repo.observeAiCheck(id)

    private val _asking = MutableStateFlow<Set<Long>>(emptySet())
    val asking: StateFlow<Set<Long>> = _asking.asStateFlow()
    private var checking = false

    /** Checks new email transactions. Called when the app comes to the front and after a sync. */
    fun runSmartChecks() {
        if (checking || !settings.smartSuggestionsEnabled) return
        checking = true
        viewModelScope.launch {
            try {
                OnDeviceModel.refresh()
                if (OnDeviceModel.status.value == AiStatus.READY) withContext(Dispatchers.IO) { checker.checkNew() }
            } finally {
                checking = false
            }
        }
    }

    fun downloadAiModel() = viewModelScope.launch { OnDeviceModel.download() }

    /** "Ask AI" on one transaction. The answer appears on the transaction. */
    fun askAi(id: Long) {
        if (id in _asking.value) return
        _asking.value = _asking.value + id
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { checker.askAbout(id) }
            } finally {
                _asking.value = _asking.value - id
            }
            if (result == null) _message.value = "The on-device AI couldn't answer right now. Try again in a minute."
        }
    }

    // ---- Ask in plain words ----

    /** The question screen's state. [notUnderstood] = the model couldn't read it as a money question. */
    data class AskState(
        val question: String = "",
        val busy: Boolean = false,
        val answer: String? = null,
        val result: dev.expensetracker.ai.MoneyResult? = null,
        val rows: List<TxnWithAccount> = emptyList(),
        val notUnderstood: Boolean = false,
        val unavailable: Boolean = false,
    )
    private val _ask = MutableStateFlow(AskState())
    val ask: StateFlow<AskState> = _ask.asStateFlow()

    /**
     * Answers a question: the on-device model only turns it into a filter (and may reword the
     * answer); the app finds the transactions and does every sum itself.
     */
    fun askQuestion(question: String) {
        val q = question.trim()
        if (q.isEmpty() || _ask.value.busy) return
        _ask.value = AskState(question = q, busy = true)
        viewModelScope.launch {
            val today = YearMonth.now()
            val categories = (categoriesFor(false) + categoriesFor(true)).distinct()
            val filterText = OnDeviceModel.ask(dev.expensetracker.ai.MoneyQuestion.prompt(q, today, categories))
            if (filterText == null) {
                _ask.value = AskState(question = q, unavailable = true)
                return@launch
            }
            val query = dev.expensetracker.ai.MoneyQuestion.parse(filterText, today, categories)
            if (query == null) {
                _ask.value = AskState(question = q, notUnderstood = true)
                return@launch
            }
            val (result, rows) = withContext(Dispatchers.IO) {
                val list = repo.months(query.from, query.to.plusMonths(1)).first()
                    .filter { it.account?.ownership != Ownership.NOT_MINE }
                val savings = accounts.value.filter { it.isSavings && it.ownership != Ownership.NOT_MINE }
                val entries = list.map { it.toEntry(savings) }
                val zone = java.time.ZoneId.systemDefault()
                val buckets = MonthOverview.buckets(entries, MonthOverview.savingsPayees(entries, zone))
                val moneyRows = list.map {
                    dev.expensetracker.ai.MoneyRow(it.txn.id, it.txn.amountPaise, it.txn.timestamp, it.txn.category, it.txn.merchant, buckets[it.txn.id])
                }
                val r = dev.expensetracker.ai.MoneyQuestion.answer(query, moneyRows, zone)
                val byId = list.associateBy { it.txn.id }
                r to r.ids.mapNotNull { byId[it] }
            }
            val reworded = if (result.count > 0) OnDeviceModel.ask(dev.expensetracker.ai.MoneyQuestion.rewordPrompt(q, result)) else null
            _ask.value = AskState(
                question = q,
                answer = dev.expensetracker.ai.MoneyQuestion.checkedSentence(reworded, result),
                result = result,
                rows = rows,
            )
        }
    }
    fun clearAsk() { _ask.value = AskState() }

    // ---- Voice entry ----

    data class VoiceState(
        val heard: String = "",
        val busy: Boolean = false,
        val entries: List<dev.expensetracker.ai.VoiceEntry>? = null,
    )
    private val _voice = MutableStateFlow(VoiceState())
    val voice: StateFlow<VoiceState> = _voice.asStateFlow()

    /** Splits what was said into entries for the user to check. Nothing is saved until they tap Save. */
    fun understandVoice(spoken: String) {
        val text = spoken.trim()
        if (text.isEmpty()) return
        _voice.value = VoiceState(heard = text, busy = true)
        viewModelScope.launch {
            val categories = categoriesFor(false)
            val answer = OnDeviceModel.ask(dev.expensetracker.ai.VoiceEntries.prompt(text, categories))
            val entries = answer?.let { dev.expensetracker.ai.VoiceEntries.parse(it, text, categories) }
                ?.takeIf { it.isNotEmpty() } ?: dev.expensetracker.ai.VoiceEntries.fallback(text)
            _voice.value = VoiceState(heard = text, entries = entries)
        }
    }
    fun clearVoice() { _voice.value = VoiceState() }

    /** Saves the checked entries as cash spends today. */
    fun saveVoiceEntries(entries: List<dev.expensetracker.ai.VoiceEntry>) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        entries.filter { it.amountPaise > 0 }.forEach {
            repo.addManual(it.amountPaise, false, it.category, it.note, "", null, now)
        }
        _message.value = "Saved ${entries.size} cash ${if (entries.size == 1) "spend" else "spends"}"
        _voice.value = VoiceState()
    }

    fun keepAsReal(id: Long) = viewModelScope.launch { repo.keepAsReal(id) }
    fun acceptAiCategory(id: Long, category: String) = viewModelScope.launch { repo.acceptAiCategory(id, category) }
    fun dismissAi(id: Long) = viewModelScope.launch { repo.dismissAi(id) }

    fun setReminder(enabled: Boolean, minuteOfDay: Int) {
        settings.reminderEnabled = enabled
        settings.reminderMinuteOfDay = minuteOfDay
        CashReminder.schedule(app, replace = true)
    }

    fun exportCsv(uri: Uri) = runBusy {
        val records = repo.exportRecords()
        withContext(Dispatchers.IO) {
            app.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter(Charsets.UTF_8).use { w ->
                CsvCodec.write(records, w)
            }
        }
        _message.value = "Exported ${records.size} transactions"
    }

    fun importCsv(uri: Uri) = runBusy {
        val text = withContext(Dispatchers.IO) {
            app.contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val parsed = CsvCodec.read(text)
        val added = repo.importRecords(parsed.records)
        val skipped = parsed.records.size - added
        _message.value = buildString {
            append("Imported $added transactions")
            if (skipped > 0) append(", $skipped already present")
            if (parsed.errors.isNotEmpty()) append(". ${parsed.errors.size} rows had errors: ${parsed.errors.first()}")
        }
    }

    private fun runBusy(block: suspend () -> Unit) = viewModelScope.launch {
        _busy.value = true
        try {
            block()
        } catch (e: Exception) {
            _message.value = "Failed: ${e.message ?: e.javaClass.simpleName}"
            if (_gmail.value.activity != null) refreshGmailState()
        } finally {
            _busy.value = false
        }
    }
}
