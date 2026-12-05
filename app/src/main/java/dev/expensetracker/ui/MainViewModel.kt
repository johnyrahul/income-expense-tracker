package dev.expensetracker.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import dev.expensetracker.data.Ownership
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
import dev.expensetracker.sync.GoogleAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth

data class CategoryTotal(val category: String, val totalPaise: Long)

/** One budget head for a month: its limit (null when only spent, not budgeted) and what was spent. */
data class BudgetLine(val category: String, val limitPaise: Long?, val spentPaise: Long, val oneMonthOnly: Boolean) {
    val overPaise: Long get() = limitPaise?.let { spentPaise - it } ?: 0
    val isOver: Boolean get() = limitPaise != null && spentPaise > limitPaise
}

data class BudgetMonth(
    val month: YearMonth,
    /** Budgeted heads, most overspent first. */
    val lines: List<BudgetLine> = emptyList(),
    /** Spending in categories without a budget. */
    val unbudgeted: List<CategoryTotal> = emptyList(),
) {
    val limitPaise: Long get() = lines.sumOf { it.limitPaise ?: 0 }
    val spentInBudgetPaise: Long get() = lines.sumOf { it.spentPaise }
    val overCount: Int get() = lines.count { it.isOver }
}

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
}

/** The transaction lists that the overview cards open. */
enum class OverviewList(val title: String, val buckets: Set<Bucket>) {
    INCOME("Income", setOf(Bucket.INCOME)),
    SPENT("Spent", setOf(Bucket.SPENT, Bucket.REFUND)),
    INVESTED("Invested", setOf(Bucket.INVESTED)),
    MOVED("Transfers & card bills", setOf(Bucket.MOVED)),
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ExpenseTrackerApp
    private val repo = app.repository
    val settings = app.settings

    init {
        loadCustomCategories()
    }

    private val _month = MutableStateFlow(YearMonth.now())
    val month: StateFlow<YearMonth> = _month.asStateFlow()

    /** null = all accounts. */
    private val _accountFilter = MutableStateFlow<Long?>(null)
    val accountFilter: StateFlow<Long?> = _accountFilter.asStateFlow()

    val accounts: StateFlow<List<Account>> = repo.allAccounts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val reviewCount: StateFlow<Int> = repo.needsReviewCount.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val needsReview: StateFlow<List<TxnWithAccount>> = repo.needsReview.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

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
    ) { list, m, accountId ->
        val zone = java.time.ZoneId.systemDefault()
        val own = list.filter { it.account?.ownership != Ownership.NOT_MINE }
            .filter { accountId == null || it.txn.accountId == accountId }
        val entries = own.associate { it.txn.id to it.toEntry() }
        fun monthOf(t: TxnWithAccount) = YearMonth.from(t.txn.timestamp.toLocalDate())
        val current = own.filter { monthOf(it) == m }
        val currentEntries = current.map { entries.getValue(it.txn.id) }
        val previousEntries = own.filter { monthOf(it) == m.minusMonths(1) }.map { entries.getValue(it.txn.id) }
        val buckets = MonthOverview.buckets(currentEntries)
        val totals = MonthOverview.totals(currentEntries, buckets)
        val before = MonthOverview.totals(
            MonthOverview.comparisonWindow(previousEntries, m, java.time.LocalDate.now(zone), zone),
        )
        val history = entries.values.toList()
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

    private fun TxnWithAccount.toEntry() = OverviewEntry(
        id = txn.id,
        amountPaise = txn.amountPaise,
        isIncome = txn.isIncome,
        timestamp = txn.timestamp,
        category = txn.category,
        merchant = txn.merchant,
        intoSavings = account?.isSavings == true,
    )

    // ---- Budgets ----

    /** Spending per category in a list of transactions (own accounts, no transfers or card bills). */
    private fun spendByCategory(list: List<TxnWithAccount>): Map<String, Long> =
        list.filter {
            !it.txn.isIncome && it.account?.ownership != Ownership.NOT_MINE &&
                it.txn.category !in Categorizer.NON_SPEND_CATEGORIES
        }.groupBy { it.txn.category }.mapValues { (_, items) -> items.sumOf { it.txn.amountPaise } }

    /** Limits that apply in [month]: every-month ones, overridden by ones set for that month. */
    private fun limitsFor(budgets: List<dev.expensetracker.data.Budget>, month: YearMonth): Map<String, Pair<Long, Boolean>> {
        val key = month.toString()
        val every = budgets.filter { it.month.isEmpty() }.associate { it.category to (it.amountPaise to false) }
        val only = budgets.filter { it.month == key }.associate { it.category to (it.amountPaise to true) }
        return every + only
    }

    private fun budgetMonth(month: YearMonth, list: List<TxnWithAccount>, budgets: List<dev.expensetracker.data.Budget>): BudgetMonth {
        val spent = spendByCategory(list)
        val limits = limitsFor(budgets, month)
        val lines = limits.map { (c, l) -> BudgetLine(c, l.first, spent[c] ?: 0, l.second) }
            .sortedWith(compareByDescending<BudgetLine> { it.isOver }.thenByDescending { it.overPaise })
        val unbudgeted = spent.filterKeys { it !in limits }.map { (c, v) -> CategoryTotal(c, v) }.sortedByDescending { it.totalPaise }
        return BudgetMonth(month, lines, unbudgeted)
    }

    val budget: StateFlow<BudgetMonth> = combine(
        _month.flatMapLatest { m -> repo.month(m) },
        _month,
        repo.budgets,
    ) { list, m, budgets -> budgetMonth(m, list, budgets) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, BudgetMonth(YearMonth.now()))

    /** The six months up to the selected one, oldest first, for the budget history. */
    val budgetHistory: StateFlow<List<BudgetMonth>> = combine(
        _month.flatMapLatest { m -> repo.months(m.minusMonths(5), m.plusMonths(1)) },
        _month,
        repo.budgets,
    ) { list, m, budgets ->
        (5 downTo 0).map { back ->
            val month = m.minusMonths(back.toLong())
            budgetMonth(month, list.filter { YearMonth.from(java.time.Instant.ofEpochMilli(it.txn.timestamp).atZone(java.time.ZoneId.systemDefault())) == month }, budgets)
        }
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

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
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id) }
    fun renameAccount(account: Account, name: String) = viewModelScope.launch { repo.renameAccount(account, name) }

    /** Transactions per account id, for the accounts list. */
    val accountCounts: StateFlow<Map<Long?, Int>> = repo.countsByAccount
        .map { list -> list.associate { it.accountId to it.n } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Saves the edit-account dialog: name and savings flag, one after the other. */
    fun editAccount(account: Account, name: String, savings: Boolean) = runBusy {
        if (name.isNotBlank() && name != account.name) repo.renameAccount(account, name)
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

    fun addManual(amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String, accountId: Long?, timestamp: Long) =
        viewModelScope.launch { repo.addManual(amountPaise, isIncome, category, merchant, note, accountId, timestamp) }

    fun scanSms() = runBusy {
        val added = app.smsImporter.scanInbox()
        _message.value = if (added == 0) "No new bank SMS found" else "Added $added transactions from SMS"
    }

    fun scanWholeSmsInbox() = runBusy {
        val added = app.smsImporter.scanWholeInbox()
        _message.value = if (added == 0) "No new bank SMS found in the full inbox" else "Added $added older transactions from SMS"
    }

    fun hasSmsPermission() = app.smsImporter.hasPermission()

    data class GmailUi(
        val email: String,
        val needsSignIn: Boolean,
        val lastCheckAt: Long,
        val lastAdded: Int,
        val lastScanned: Int,
        val lastError: String,
        val lastErrorAt: Long,
        /** What is happening right now ("Signing in…", "Fetching emails…"), or null. */
        val activity: String? = null,
    )

    private fun gmailSnapshot(activity: String? = null) = GmailUi(
        email = settings.gmailAddress,
        needsSignIn = settings.gmailNeedsSignIn,
        lastCheckAt = settings.lastEmailCheckAt,
        lastAdded = settings.lastEmailAdded,
        lastScanned = settings.lastEmailScanned,
        lastError = settings.gmailLastError,
        lastErrorAt = settings.gmailLastErrorAt,
        activity = activity,
    )
    private val _gmail = MutableStateFlow(gmailSnapshot())
    val gmail: StateFlow<GmailUi> = _gmail.asStateFlow()
    fun refreshGmailState(activity: String? = null) { _gmail.value = gmailSnapshot(activity) }

    /** Set when Google needs to show its sign-in/consent screen; the UI launches it. */
    private val _signInIntent = MutableStateFlow<PendingIntent?>(null)
    val signInIntent: StateFlow<PendingIntent?> = _signInIntent.asStateFlow()
    fun signInLaunched() { _signInIntent.value = null }

    private fun gmailFailed(message: String) {
        settings.recordGmailError(message)
        refreshGmailState()
        _message.value = message
    }

    fun startGmailSignIn() = runBusy {
        refreshGmailState("Opening Google sign-in…")
        when (val r = app.googleAuth.authorize()) {
            is GoogleAuth.Result.Token -> finishSignIn(r.accessToken)
            is GoogleAuth.Result.NeedsUser -> {
                refreshGmailState("Waiting for you to pick an account…")
                _signInIntent.value = r.pendingIntent
            }
            is GoogleAuth.Result.Failed -> gmailFailed(r.message)
        }
    }

    fun onSignInResult(resultCode: Int, data: Intent?) = runBusy {
        refreshGmailState("Checking Google's answer…")
        when (val r = app.googleAuth.resultFromIntent(resultCode, data)) {
            is GoogleAuth.Result.Token -> finishSignIn(r.accessToken)
            is GoogleAuth.Result.NeedsUser -> gmailFailed("Sign-in wasn't completed. Tap Sign in with Google to try again.")
            is GoogleAuth.Result.Failed -> gmailFailed(r.message)
        }
    }

    private suspend fun finishSignIn(token: String) {
        refreshGmailState("Signed in. Checking Gmail access…")
        val email = try {
            app.gmailImporter.profileEmail(token)
        } catch (e: GmailImporter.GmailApiException) {
            gmailFailed(app.gmailImporter.explain(e))
            return
        } catch (e: java.io.IOException) {
            gmailFailed("Couldn't reach Gmail: ${e.message}")
            return
        }
        settings.gmailAddress = email
        settings.gmailNeedsSignIn = false
        settings.clearGmailError()
        _message.value = "Connected $email. Fetching bank alerts…"
        syncGmailInternal()
    }

    fun disconnectGmail() {
        settings.gmailAddress = ""
        settings.gmailNeedsSignIn = false
        settings.lastEmailStatus = ""
        settings.lastEmailScan = 0
        settings.lastEmailCheckAt = 0
        settings.lastEmailAdded = 0
        settings.lastEmailScanned = 0
        settings.clearGmailError()
        refreshGmailState()
        _message.value = "Gmail disconnected. To fully revoke access, remove the app at myaccount.google.com/permissions."
    }

    fun syncGmail() = runBusy { syncGmailInternal() }

    private suspend fun syncGmailInternal() {
        refreshGmailState("Fetching bank alert emails…")
        val r = app.gmailImporter.sync()
        refreshGmailState()
        _message.value = r.error ?: "Checked ${r.scanned} emails, added ${r.added} transactions"
    }

    fun setReminder(enabled: Boolean, minuteOfDay: Int) {
        settings.reminderEnabled = enabled
        settings.reminderMinuteOfDay = minuteOfDay
        CashReminder.schedule(app)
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
