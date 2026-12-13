package dev.expensetracker.data

import kotlinx.coroutines.flow.map
import androidx.room.withTransaction
import dev.expensetracker.parser.AccountKind
import dev.expensetracker.parser.BondPlatformEmails
import dev.expensetracker.parser.BrokerTopUp
import dev.expensetracker.parser.BrokerTopUps
import dev.expensetracker.parser.CardPaymentConfirmation
import dev.expensetracker.parser.CardPaymentConfirmations
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.parser.CsvRecord
import dev.expensetracker.parser.FundAllotment
import dev.expensetracker.parser.FundAllotments
import dev.expensetracker.parser.FundOrders
import dev.expensetracker.parser.MonthOverview
import dev.expensetracker.parser.PaymentMode
import dev.expensetracker.parser.PlatformEmail
import dev.expensetracker.parser.PlatformEmails
import dev.expensetracker.parser.StatementParser
import kotlinx.coroutines.flow.Flow
import dev.expensetracker.parser.ParsedTransaction
import dev.expensetracker.parser.TransactionParser
import dev.expensetracker.parser.TxnType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.YearMonth

class TransactionRepository(
    internal val db: AppDatabase,
    /** The current time; tests set it. */
    internal val now: () -> Long = System::currentTimeMillis,
) {
    internal val accounts = db.accountDao()
    internal val txns = db.txnDao()
    internal val statements = db.statementDao()
    internal val rules = db.merchantRuleDao()
    internal val budgetDao = db.budgetDao()
    internal val aiChecks = db.aiCheckDao()

    // ---- On-device AI suggestions ----

    /** Transactions of [month] held back as a likely offer, waiting for the user. */
    fun heldIn(month: YearMonth) = aiChecks.observeHeldBetween(month.startMillis(), month.plusMonths(1).startMillis())
    /** AI suggestions the user hasn't answered, by transaction id. */
    val openAiChecks = aiChecks.observeOpen().map { list -> list.associateBy { it.txnId } }
    fun observeAiCheck(txnId: Long) = aiChecks.observe(txnId)

    /** "It's real": counts it again and keeps it. */
    suspend fun keepAsReal(txnId: Long) = aiChecks.settle(txnId)

    /**
     * Uses the suggested category, as if the user picked it, and remembers it for the payee
     * (like "Same for this merchant"), so their future payments get it without asking.
     */
    suspend fun acceptAiCategory(txnId: Long, category: String) {
        setCategory(txnId, category, true)
        aiChecks.settle(txnId)
    }

    /** Hides the suggestion. A held transaction counts again (the user decided it's fine). */
    suspend fun dismissAi(txnId: Long) = aiChecks.settle(txnId)

    val budgets = budgetDao.observeAll()

    /** Sets a category's limit for [month] only, or for every month when [month] is null. */
    suspend fun setBudget(category: String, amountPaise: Long, month: YearMonth?) =
        budgetDao.upsert(Budget(month?.toString().orEmpty(), category, amountPaise))

    suspend fun deleteBudget(category: String, month: YearMonth?) = budgetDao.delete(month?.toString().orEmpty(), category)

    val allAccounts = accounts.observeAll()
    val countsByAccount = txns.observeCountsByAccount()
    val accountSamples = txns.observeSamples()
    val needsReview = txns.observeNeedsReview()
    val needsReviewCount = txns.observeNeedsReviewCount()

    fun month(month: YearMonth) = txns.observeBetween(month.startMillis(), month.plusMonths(1).startMillis())
    /** Transactions from the start of [from] up to (not including) the start of [until]. */
    fun months(from: YearMonth, until: YearMonth) = txns.observeBetween(from.startMillis(), until.startMillis())
    fun observe(id: Long) = txns.observe(id)

    suspend fun messageAlreadyImported(sourceKey: String, ignoreRead: Boolean = false) =
        txns.existsSourceKey(sourceKey) || txns.wasDeleted(sourceKey) || txns.wasMatched(sourceKey) ||
            (!ignoreRead && txns.wasRead(sourceKey))

    /**
     * An email transaction stored with little more than its subject (earlier builds couldn't read
     * some emails' bodies), which the user hasn't edited: worth reading again.
     */
    suspend fun emailBodyMissing(sourceKey: String): Boolean {
        // An email that matched an SMS transaction, saved before the email's text was kept.
        txns.getMatch(sourceKey)?.let { return it.source == Sources.EMAIL && it.text.isBlank() }
        val t = txns.getBySourceKey(sourceKey) ?: return false
        return t.source == Sources.EMAIL && contentLength(t.rawText) < SHORT_EMAIL_TEXT
    }

    /** Text length without runs of blank space (Axis emails start with ~1,500 blank characters). */
    internal fun contentLength(text: String) = text.replace(WHITESPACE, " ").trim().length

    /**
     * Updates an email transaction with the full text of its email: payee, reference and, if the
     * user hasn't confirmed it, the category. Amount, date and account are kept.
     */
    suspend fun refreshEmailText(sourceKey: String, text: String, sender: String?): Boolean = db.withTransaction {
        txns.getMatch(sourceKey)?.let { m ->
            if (m.text.isNotBlank()) return@withTransaction false
            txns.setMatchText(sourceKey, text)
            return@withTransaction true
        }
        val t = txns.getBySourceKey(sourceKey) ?: return@withTransaction false
        if (t.source != Sources.EMAIL || contentLength(text) <= contentLength(t.rawText)) return@withTransaction false
        if (isPlatformEmail(t.rawText) || isPlatformEmail(text)) return@withTransaction false
        if (t.userSet) {
            // The user's payee and category stay; only the text shown is the email's.
            txns.update(t.copy(rawText = text))
            return@withTransaction true
        }
        val parsed = TransactionParser.parse(text, sender) ?: return@withTransaction false
        if (parsed.amountPaise != t.amountPaise) return@withTransaction false
        val merchant = if (t.merchantSet || FundOrders.namesAFund(t.merchant)) t.merchant
            else allottedFund(t) ?: parsed.merchant?.takeIf { it.isNotBlank() } ?: t.merchant
        val (category, confident) = categorize(parsed.copy(merchant = merchant), text, t.accountId?.let { accounts.get(it) })
        val recategorize = t.needsReview || t.merchant.isBlank()
        txns.update(
            t.copy(
                rawText = text,
                merchant = merchant,
                reference = t.reference.ifBlank { parsed.reference.orEmpty() },
                category = if (recategorize) category else t.category,
                needsReview = if (recategorize) !confident else t.needsReview,
            ),
        )
        true
    }

    /** Remembers that an email was downloaded and parsed, so it is never downloaded again. */
    suspend fun markEmailRead(sourceKey: String) = txns.markRead(ReadEmail(sourceKey, System.currentTimeMillis()))

    /**
     * Remembers that an email was read, with its text, so later passes after a parser fix can
     * read it again from here instead of downloading it.
     */
    suspend fun saveEmailRead(sourceKey: String, subject: String, sender: String?, receivedAt: Long, body: String) =
        txns.saveRead(ReadEmail(sourceKey, now(), subject, sender, receivedAt, body))

    /** An email read before, with its text, or null when it was never read or its text wasn't kept. */
    suspend fun storedEmail(sourceKey: String): ReadEmail? = txns.getRead(sourceKey)?.takeIf { it.body != null }

    /** Runs [block] as one database transaction, so the screens update once for the whole batch. */
    suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    /** Forgets which emails were read, so the next sync parses them all again (parser upgrades). */
    suspend fun forgetReadEmails() = txns.clearRead()

    /** Messages that matched a payment already recorded from another source (see [SourceMatch]). */
    val sourceMatches = txns.observeMatches()

    /**
     * The text of an email that reported the same payment as transaction [txnId] (e.g. one
     * imported from SMS), or "" if none. Email alerts carry more detail, so it's shown first.
     */
    fun observeMatchedEmailText(txnId: Long) = txns.observeMatchesFor(txnId).map { ms ->
        ms.firstOrNull { it.source == Sources.EMAIL && it.text.isNotBlank() }?.text.orEmpty()
    }

    /**
     * Parses a bank SMS/email and stores it. Returns true when a new transaction was added.
     * Skips non-transactions, messages seen before, and the same payment reported by both SMS and email.
     */
    suspend fun ingestMessage(
        text: String, sender: String?, timestamp: Long, source: String, sourceKey: String, ignoreRead: Boolean = false,
    ): Boolean {
        if (messageAlreadyImported(sourceKey, ignoreRead)) return false
        // Investment platforms' and bill-payment apps' own emails are records of their own.
        when (val e = PlatformEmails.recognize(text)) {
            is PlatformEmail.BondPurchase -> return ingestBondPurchase(e.purchase, text, timestamp, source, sourceKey)
            is PlatformEmail.BondPayout -> return ingestBondPayout(e.payout, text, timestamp, source, sourceKey)
            // Paytm Money "Order Sent to AMC": the record of the SIP; the bank's BSE debit, if any, merges into it.
            is PlatformEmail.FundOrderEmail -> return ingestPlatformPurchase(e.order.amountPaise, e.order.fund, e.order.reference, text, timestamp, source, sourceKey)
            is PlatformEmail.Allotment -> return ingestPlatformPurchase(e.allotment.amountPaise, e.allotment.fund, e.allotment.orderId, text, timestamp, source, sourceKey)
            // Paytm Money "Funds Added Successfully" / "Payment to Trading Account Failed".
            is PlatformEmail.TopUp -> return ingestTopUp(e.topUp, text, timestamp, source, sourceKey)
            // CRED "your credit card bill payment was successful": the card's payment received.
            is PlatformEmail.CardPayment -> return ingestCardPayment(e.payment, text, timestamp, source, sourceKey)
            null -> Unit
        }
        val parsed = TransactionParser.parse(text, sender) ?: return false
        if (!isFromAccountProvider(parsed)) return false
        return db.withTransaction {
            val account = accountFor(parsed, text)
            // Alerts for an account the user said isn't theirs are ignored.
            if (account?.ownership == Ownership.NOT_MINE) return@withTransaction false
            val same = parsed.reference?.let { txns.findByReference(it, parsed.amountPaise) }
                ?: findDuplicate(parsed, account?.id, timestamp, source, sourceKey, text)
            if (same != null) {
                // Already recorded (e.g. by SMS): note that this source saw it too.
                txns.addMatch(SourceMatch(sourceKey, same.id, source, text))
                // A bill first seen as an app receipt was paid from this bank account or card.
                if (!parsed.isAppReceipt && account != null && !same.userSet && same.accountId in appReceiptAccountIds()) {
                    txns.update(same.copy(accountId = account.id, mode = parsed.mode.name))
                }
                return@withTransaction false
            }
            val (category, confident) = categorize(parsed, text, account)
            // The card's own payment-received alert for a payment a bill-payment app confirmed first.
            if (account != null && account.kind == AccountKinds.CREDIT_CARD && parsed.type == TxnType.CREDIT) {
                confirmedCardPayment(account.id, parsed.amountPaise, timestamp)?.let { c ->
                    txns.addMatch(SourceMatch(sourceKey, c.id, source, text))
                    return@withTransaction false
                }
            }
            // A fund purchase already recorded from its units-allocated email: the same payment.
            if (account != null && parsed.type == TxnType.DEBIT && category == MonthOverview.INVESTMENTS) {
                allotmentPaidBy(parsed.amountPaise, timestamp, text)?.let { a ->
                    txns.addMatch(SourceMatch(sourceKey, a.id, source, text))
                    txns.update(a.copy(accountId = account.id, mode = parsed.mode.name))
                    return@withTransaction false
                }
            }
            val id = txns.insert(
                Txn(
                    amountPaise = parsed.amountPaise,
                    isIncome = parsed.type == TxnType.CREDIT,
                    timestamp = timestamp,
                    merchant = parsed.merchant.orEmpty(),
                    category = category,
                    needsReview = !confident,
                    accountId = account?.id,
                    mode = parsed.mode.name,
                    source = source,
                    sourceKey = sourceKey,
                    reference = parsed.reference.orEmpty(),
                    rawText = text,
                ),
            )
            if (id > 0) txns.get(id)?.let { linkSelfTransfer(it) }
            id > 0
        }
    }

    /**
     * Sets (or clears, with null) the category every spend on [account] gets. Its spends the user
     * hasn't categorised themselves move to that category and leave the review queue.
     */
    suspend fun setDefaultCategory(account: Account, category: String?) = db.withTransaction {
        val fresh = accounts.get(account.id) ?: return@withTransaction
        val value = category?.trim()?.takeIf { it.isNotEmpty() }
        accounts.update(fresh.copy(defaultCategory = value))
        if (value == null) return@withTransaction
        txns.getSpendsOn(account.id)
            .filter { !it.userSet && it.category !in Categorizer.NON_SPEND_CATEGORIES && (it.category != value || it.needsReview) }
            .forEach { txns.update(it.copy(category = value, needsReview = false)) }
    }

    suspend fun setSavings(account: Account, savings: Boolean) = db.withTransaction {
        val fresh = accounts.get(account.id) ?: return@withTransaction
        accounts.update(fresh.copy(isSavings = savings))
        if (savings) txns.getIncomeOn(account.id).forEach { t -> txns.get(t.id)?.let { linkSelfTransfer(it) } }
    }

    internal suspend fun categorize(parsed: ParsedTransaction, text: String, account: Account? = null): Pair<String, Boolean> {
        // The user said every spend on this account is one category (a fuel card's spends are Fuel).
        account?.defaultCategory?.takeIf { parsed.type == TxnType.DEBIT && !parsed.isCardBillPayment }?.let { return it to true }
        Categorizer.merchantKey(parsed.merchant)?.let { key ->
            rules.get(key)?.let { return it.category to true }
        }
        val guess = Categorizer.categorize(parsed, text)
        return guess.category to guess.confident
    }

    /**
     * Only alerts from a bank, card or wallet that name it count. Merchants' and billers' receipts
     * (Airtel, Jio, insurers, fund houses, "added to Zomato Money") repeat a payment the bank
     * already reported, or are store credit, so they would double count.
     */
    internal fun isFromAccountProvider(p: ParsedTransaction) = p.bank != null || p.accountLast4 != null

    /**
     * Finds the user's own account for a message.
     * - No number: the bank's only numbered account of that kind. With none numbered yet, the bank's
     *   unnumbered account (e.g. a card whose alerts never show its number). With several, none,
     *   since we can't tell which one it was (no catch-all "HDFC A/c" mixing them).
     * - No bank (a UPI app's alert, e.g. SBI Pay about an HDFC account): the one account with that
     *   number, else none.
     */
    internal suspend fun accountFor(p: ParsedTransaction, rawText: String = ""): Account? {
        if (p.bank == null && p.accountLast4 == null) return null
        val kind = when (p.accountKind) {
            AccountKind.CREDIT_CARD -> AccountKinds.CREDIT_CARD
            AccountKind.WALLET -> AccountKinds.WALLET
            AccountKind.BANK -> AccountKinds.BANK
        }
        // One card per person (Scapia): every alert goes to the bank's one card, whatever digits it shows.
        p.bank?.let { bank -> if (TransactionParser.isSingleCardAlert(rawText, p)) return getOrCreateAccount(bank, "", kind, null) }
        val last4 = p.accountLast4 ?: run {
            val bankName = p.bank!!
            val numbered = accounts.findNumbered(bankName, kind)
            return when (numbered.size) {
                0 -> getOrCreateAccount(bankName, "", kind, null)
                1 -> numbered.single()
                else -> null
            }
        }
        val bank = p.bank ?: return accounts.findByLast4(last4, kind).singleOrNull()
        return getOrCreateAccount(bank, last4, kind, null)
    }

    /** Renames a transaction's payee; later updates and re-scans keep the name. */
    suspend fun renameMerchant(t: Txn, name: String) = txns.update(t.copy(merchant = name.trim(), merchantSet = true))

    suspend fun getOrCreateAccount(bank: String, last4: String, kind: String, name: String?): Account {
        accounts.findAlias(bank, last4, kind)?.let { alias -> accounts.get(alias.accountId)?.let { return it } }
        accounts.find(bank, last4, kind)?.let { return it }
        val label = name?.takeIf { it.isNotBlank() } ?: defaultAccountName(bank, last4, kind)
        accounts.insert(Account(name = label, bank = bank, last4 = last4, kind = kind))
        return accounts.find(bank, last4, kind)!!
    }

    suspend fun cashAccount(): Account = accounts.cash() ?: run {
        accounts.insert(Account(name = "Cash", bank = "", last4 = "", kind = AccountKinds.CASH, ownership = Ownership.MINE))
        accounts.cash()!!
    }

    /**
     * Marks whose account this is. Transfers it was one side of are looked at again, so money
     * moved to an account that turns out to be someone else's stops counting as a self transfer,
     * and an account that turns out to be yours pairs with your other accounts.
     */
    suspend fun setOwnership(account: Account, ownership: Int) = db.withTransaction {
        val fresh = accounts.get(account.id) ?: return@withTransaction
        if (fresh.ownership == ownership) return@withTransaction
        accounts.update(fresh.copy(ownership = ownership))
        recheckTransfersAfterOwnership(fresh.id, wasNotMine = fresh.ownership == Ownership.NOT_MINE, nowNotMine = ownership == Ownership.NOT_MINE)
    }

    suspend fun renameAccount(account: Account, name: String) {
        val fresh = accounts.get(account.id) ?: return
        accounts.update(fresh.copy(name = name))
    }

    /**
     * Moves every transaction from [from] to [into], deletes [from], and remembers the mapping
     * so future messages for [from]'s bank + number also go to [into].
     */
    suspend fun mergeAccounts(from: Account, into: Account) {
        if (from.id == into.id) return
        db.withTransaction {
            txns.moveAccount(from.id, into.id)
            statements.moveAccount(from.id, into.id)
            accounts.repointAliases(from.id, into.id)
            accounts.upsertAlias(AccountAlias(from.bank, from.last4, from.kind, into.id))
            accounts.delete(from.id)
        }
    }

    // ---- Credit card statements (bills) ----

    val allStatements: Flow<List<CardStatement>> = statements.observeAll()
    fun observeCardPayments(since: Long) = statements.observeCardPayments(Categorizer.CARD_BILL, since)
    suspend fun getStatements() = statements.getAll()
    suspend fun getAllAccounts() = accounts.getAll()
    suspend fun getCardPayments(since: Long) = statements.getCardPayments(Categorizer.CARD_BILL, since)
    suspend fun getStatement(id: Long) = statements.get(id)

    /**
     * Records a credit card statement email. Returns true when [text] is one (so it isn't parsed as
     * a transaction). A second email for the same statement (another Gmail account, or a reminder)
     * only fills in what the first one lacked.
     */
    suspend fun ingestStatement(text: String, sender: String?, timestamp: Long, sourceKey: String): Boolean {
        val zone = ZoneId.systemDefault()
        val received = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        val p = StatementParser.parse(text, sender, received) ?: return false
        if (statements.getByKey(sourceKey) != null) return true
        db.withTransaction {
            val card = cardAccountFor(p.bank, p.cardLast4)
            if (card?.ownership == Ownership.NOT_MINE) return@withTransaction
            val statementDay = (p.statementDate ?: received).toEpochDay()
            val dueDay = p.dueDate?.toEpochDay()
            // The bank, CRED and Kiwi can each send the same bill: same card, and the same
            // statement date or due date.
            val same = statements.getAll().firstOrNull { s ->
                sameBill(s, card?.id, p.bank.orEmpty(), p.cardLast4.orEmpty(), statementDay, dueDay, p.totalDuePaise)
            }
            if (same != null) {
                statements.update(
                    same.copy(
                        totalDuePaise = same.totalDuePaise ?: p.totalDuePaise,
                        dueDate = same.dueDate ?: p.dueDate?.toEpochDay(),
                        rawText = if (same.totalDuePaise == null && p.totalDuePaise != null) text else same.rawText,
                    ),
                )
                return@withTransaction
            }
            statements.insert(
                CardStatement(
                    sourceKey = sourceKey,
                    accountId = card?.id,
                    bank = p.bank.orEmpty(),
                    last4 = p.cardLast4.orEmpty(),
                    statementDate = statementDay,
                    dueDate = p.dueDate?.toEpochDay(),
                    totalDuePaise = p.totalDuePaise,
                    rawText = text,
                ),
            )
        }
        return true
    }

    /**
     * Whether [s] is the same bill as the one described: the same card, and the same statement
     * date or due date. A replaced card's bill can come under both the old and new number, so the
     * same bank with the same due date and the same amount is the same bill too.
     */
    internal fun sameBill(s: CardStatement, accountId: Long?, bank: String, last4: String, statementDay: Long, dueDay: Long?, total: Long?): Boolean {
        val sameCard = if (s.accountId != null || accountId != null) s.accountId == accountId else s.bank == bank && s.last4 == last4
        val sameCycle = kotlin.math.abs(s.statementDate - statementDay) <= 3 || (dueDay != null && s.dueDate == dueDay)
        if (sameCard && sameCycle) return true
        return bank.isNotEmpty() && s.bank == bank && dueDay != null && s.dueDate == dueDay && total != null && s.totalDuePaise == total
    }

    /** Whether the email [key] was recorded as a statement, or as a transaction. */
    suspend fun statementKnown(key: String) = statements.getByKey(key) != null
    suspend fun isTransaction(key: String) = txns.existsSourceKey(key)

    /** The user's credit card that a statement is for: by its last digits, else the bank's only card. */
    internal suspend fun cardAccountFor(bank: String?, last4: String?): Account? {
        val kind = AccountKinds.CREDIT_CARD
        if (!last4.isNullOrBlank()) {
            if (bank != null) accounts.find(bank, last4, kind)?.let { return it }
            accounts.findByLast4(last4, kind).singleOrNull()?.let { return it }
            // ICICI masks to 3 digits in alerts: match the card whose number ends the same way.
            return accounts.getAll().filter { it.kind == kind && it.last4.length == 3 && last4.endsWith(it.last4) }.singleOrNull()
        }
        if (bank == null) return null
        val cards = accounts.getAll().filter { it.kind == kind && it.bank == bank && it.ownership != Ownership.NOT_MINE }
        return cards.singleOrNull()
    }

    /** The user marks a bill paid, or not paid. Kept as theirs: payments found later don't change it. */
    suspend fun setStatementPaid(id: Long, paid: Boolean) {
        statements.get(id)?.let { statements.update(it.copy(userPaid = paid)) }
    }

    /** The amount the user entered for a statement whose email didn't give one (null clears it). */
    suspend fun setStatementTotal(id: Long, paise: Long?) {
        statements.get(id)?.let { statements.update(it.copy(userTotalPaise = paise)) }
    }

    suspend fun markStatementNotified(id: Long, before: Boolean) {
        statements.get(id)?.let { statements.update(if (before) it.copy(notifiedBefore = true) else it.copy(notifiedDue = true)) }
    }

    suspend fun addManual(amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String, accountId: Long?, timestamp: Long) {
        txns.insert(
            Txn(
                amountPaise = amountPaise, isIncome = isIncome, timestamp = timestamp, merchant = merchant,
                category = category, needsReview = false, accountId = accountId ?: cashAccount().id,
                mode = if (accountId == null) "CASH" else "OTHER", source = Sources.MANUAL,
                sourceKey = "manual:${System.currentTimeMillis()}:${(0..Int.MAX_VALUE).random()}", note = note,
                userSet = true,
            ),
        )
    }

    /** Saves an edit of a manual entry (only those can be edited this way; alerts keep their amounts). */
    suspend fun updateManual(
        txn: Txn, amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String,
        accountId: Long?, timestamp: Long,
    ) {
        if (txn.source != Sources.MANUAL) return
        txns.update(
            txn.copy(
                amountPaise = amountPaise, isIncome = isIncome, timestamp = timestamp, merchant = merchant,
                category = category, needsReview = false, accountId = accountId ?: cashAccount().id,
                mode = if (accountId == null) "CASH" else "OTHER", note = note, userSet = true,
            ),
        )
    }

    /**
     * Sets a category and marks it reviewed. With [rememberForMerchant], future transactions from the
     * same merchant get this category, and other pending ones from it are resolved too.
     */
    suspend fun setCategory(id: Long, category: String, rememberForMerchant: Boolean) = db.withTransaction {
        val t = txns.get(id) ?: return@withTransaction
        txns.update(t.copy(category = category, needsReview = false, userSet = true))
        // Picking a category answers any open AI question on it: a held "likely offer" counts again.
        aiChecks.settle(id)
        val key = Categorizer.merchantKey(t.merchant)
        if (rememberForMerchant && key != null) {
            rules.upsert(MerchantRule(key, category))
            txns.getNeedsReview()
                .filter { Categorizer.merchantKey(it.merchant) == key && it.isIncome == t.isIncome }
                .forEach { txns.update(it.copy(category = category, needsReview = false, userSet = true)) }
        }
    }

    suspend fun update(txn: Txn) = txns.update(txn)
    /** Deletes a transaction; one that came from a message stays deleted through re-scans. */
    suspend fun delete(id: Long) = db.withTransaction {
        val t = txns.get(id) ?: return@withTransaction
        if (t.source == Sources.SMS || t.source == Sources.EMAIL) txns.addDeletedSource(DeletedSource(t.sourceKey))
        txns.delete(id)
    }

    // ---- CSV ----

    suspend fun exportRecords(): List<CsvRecord> = txns.getAllWithAccounts().map { (t, a) ->
        CsvRecord(
            dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(t.timestamp), ZoneId.systemDefault()),
            type = if (t.isIncome) TxnType.CREDIT else TxnType.DEBIT,
            amountPaise = t.amountPaise,
            category = t.category,
            merchant = t.merchant,
            accountName = a?.name.orEmpty(),
            accountKind = a?.kind.orEmpty(),
            bank = a?.bank.orEmpty(),
            accountLast4 = a?.last4.orEmpty(),
            mode = t.mode,
            source = t.source,
            needsReview = t.needsReview,
            note = t.note,
            reference = t.reference,
            sourceKey = t.sourceKey,
            rawText = t.rawText,
        )
    }

    /** Imports records; ones already present (same source key) are skipped. Returns how many were added. */
    suspend fun importRecords(records: List<CsvRecord>): Int = db.withTransaction {
        var added = 0
        for (r in records) {
            val key = r.sourceKey.ifBlank { "import:${r.dateTime}:${r.type}:${r.amountPaise}:${r.merchant}:${r.note}" }
            if (messageAlreadyImported(key)) continue
            val account = if (r.accountKind.isBlank() && r.accountName.isBlank()) {
                null
            } else {
                getOrCreateAccount(r.bank, r.accountLast4, r.accountKind.ifBlank { AccountKinds.BANK }, r.accountName)
            }
            val id = txns.insert(
                Txn(
                    amountPaise = r.amountPaise,
                    isIncome = r.type == TxnType.CREDIT,
                    timestamp = r.dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    merchant = r.merchant,
                    category = r.category,
                    needsReview = r.needsReview,
                    accountId = account?.id,
                    mode = r.mode.ifBlank { "OTHER" },
                    source = r.source.ifBlank { Sources.IMPORT },
                    sourceKey = key,
                    reference = r.reference,
                    note = r.note,
                    rawText = r.rawText,
                    userSet = !r.needsReview,
                ),
            )
            if (id > 0) added++
        }
        added
    }

    companion object {
        /** Email text shorter than this is probably the subject alone. */
        internal const val SHORT_EMAIL_TEXT = 200

        internal const val DAY = 24 * 60 * 60 * 1000L
        /** How far apart a bill-payment app's confirmation and the card's own payment-received alert can be. */
        internal const val CARD_PAYMENT_WINDOW = 3 * DAY
        internal val GREETING = Regex("""\b(?:hello|hi|dear)\s+([A-Za-z][A-Za-z.]*(?:\s+[A-Za-z][A-Za-z.]*){0,3})\s*,""", RegexOption.IGNORE_CASE)
        internal val GENERIC_GREETEES = setOf("customer", "sir", "madam", "user", "investor", "valued", "cardholder", "card", "member", "there")
        /** How far apart a fund order's two platform emails can be. */
        internal const val ORDER_WINDOW = 15 * DAY
        /** How far apart a bill-pay app's receipt and the bank's alert for that bill can be. */
        internal const val RECEIPT_WINDOW = 2 * 60 * 60 * 1000L
        internal val RECHECKED_CATEGORIES = setOf(Categorizer.CARD_BILL, Categorizer.SELF_TRANSFER, "Investments")
        internal val WHITESPACE = Regex("""\s+""")
        internal val TIME_IN_TEXT = Regex("""\b\d{1,2}:\d{2}:\d{2}\b""")
        internal val ISO_DATE_TIME = Regex("""\b(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})\b""")
        internal val DATE_AT_TIME = Regex("""\b(\d{2})-(\d{2})-(\d{4})\s+at\s+(\d{1,2}):(\d{2})\s*([ap]m)\b""", RegexOption.IGNORE_CASE)

        /** The payment's date and time named in an alert, in minutes since 1970 (no time zone), or null. */
        internal fun minuteIn(text: String): Long? {
            val dt = ISO_DATE_TIME.find(text)?.destructured?.let { (y, mo, d, h, mi) ->
                runCatching { java.time.LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt()) }.getOrNull()
            } ?: DATE_AT_TIME.find(text)?.destructured?.let { (d, mo, y, h, mi, ampm) ->
                val hour = h.toInt() % 12 + if (ampm.equals("pm", ignoreCase = true)) 12 else 0
                runCatching { java.time.LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), hour, mi.toInt()) }.getOrNull()
            } ?: return null
            return dt.toEpochSecond(java.time.ZoneOffset.UTC) / 60
        }
        internal val TRANSFER_MODES = setOf("UPI", "IMPS", "NEFT", "RTGS", "NET_BANKING", "OTHER")

        /** Lowercase letters and digits only, so invisible spacing differences don't matter. */
        fun normalizeText(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

        /** The SMS sender from a key like "sms:AD-HDFCBK-S:123:456", or null. */
        fun senderOf(sourceKey: String): String? =
            if (sourceKey.startsWith("sms:")) sourceKey.removePrefix("sms:").substringBeforeLast(":").substringBeforeLast(":") else null

        fun defaultAccountName(bank: String, last4: String, kind: String): String {
            val what = when (kind) {
                AccountKinds.CREDIT_CARD -> "Card"
                AccountKinds.CASH -> return "Cash"
                AccountKinds.WALLET -> "FASTag"
                else -> "A/c"
            }
            val b = bank.ifBlank { "Unknown bank" }
            return if (last4.isBlank()) "$b $what" else "$b $what ••$last4"
        }
    }
}

fun YearMonth.startMillis(): Long = atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
