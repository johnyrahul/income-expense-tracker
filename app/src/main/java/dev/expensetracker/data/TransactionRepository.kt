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
    private val db: AppDatabase,
    /** The current time; tests set it. */
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val accounts = db.accountDao()
    private val txns = db.txnDao()
    private val statements = db.statementDao()
    private val rules = db.merchantRuleDao()
    private val budgetDao = db.budgetDao()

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
    private fun contentLength(text: String) = text.replace(WHITESPACE, " ").trim().length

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
        BondPlatformEmails.parsePurchase(text)?.let { return ingestBondPurchase(it, text, timestamp, source, sourceKey) }
        BondPlatformEmails.parsePayout(text)?.let { return ingestBondPayout(it, text, timestamp, source, sourceKey) }
        // Paytm Money "Order Sent to AMC": the record of the SIP; the bank's BSE debit, if any, merges into it.
        FundOrders.parse(text)?.let { return ingestPlatformPurchase(it.amountPaise, it.fund, it.reference, text, timestamp, source, sourceKey) }
        FundAllotments.parse(text)?.let { return ingestPlatformPurchase(it.amountPaise, it.fund, it.orderId, text, timestamp, source, sourceKey) }
        // Paytm Money "Funds Added Successfully" / "Payment to Trading Account Failed".
        BrokerTopUps.parse(text)?.let { return ingestTopUp(it, text, timestamp, source, sourceKey) }
        // CRED "your credit card bill payment was successful": the card's payment received.
        CardPaymentConfirmations.parse(text)?.let { return ingestCardPayment(it, text, timestamp, source, sourceKey) }
        val parsed = TransactionParser.parse(text, sender) ?: return false
        if (!isFromAccountProvider(parsed)) return false
        return db.withTransaction {
            val account = accountFor(parsed)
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
     * A fund platform's purchase email (Groww units allocated, Paytm Money order sent to AMC, Wint
     * Wealth bond purchase) is an Investments debit named after
     * the fund. If the bank's debit for it is already recorded (Investments, same amount or a little
     * stamp duty more, from 5 days before to a day after), it is that payment: the email becomes its
     * record (see [promotePlatformEmail]) and nothing is added. Otherwise the email is the transaction, with no
     * account until a bank alert for it arrives (see [allotmentPaidBy]).
     */
    private suspend fun ingestPlatformPurchase(
        amountPaise: Long, name: String, orderId: String?, text: String, timestamp: Long, source: String, sourceKey: String,
    ): Boolean =
        db.withTransaction {
            val a = FundAllotment(amountPaise, name, orderId, isSip = false)
            // The same order told twice (Paytm Money "Order Sent to AMC", then "Your Investments are
            // successful" days later, both with its Transaction ID): one purchase.
            if (orderId != null) {
                orderRecordedBy(orderId, amountPaise, timestamp)?.let { same ->
                    if (same.sourceKey != sourceKey && !txns.wasMatched(sourceKey)) txns.addMatch(SourceMatch(sourceKey, same.id, source, text))
                    return@withTransaction false
                }
            }
            val debit = txns.findDebitsBetween(a.amountPaise, FundAllotments.maxDebitFor(a.amountPaise), timestamp - 5 * DAY, timestamp + DAY)
                .filter {
                    it.sourceKey != sourceKey && it.accountId != null && it.category == MonthOverview.INVESTMENTS && allottedFund(it) == null &&
                        !isPlatformEmail(it.rawText) && mayBeSameHolder(it.rawText, text) &&
                        // Debits named by an order email before (no match kept then) only pair with that fund's order.
                        (!FundOrders.namesAFund(it.merchant) || it.merchant.equals(a.fund, ignoreCase = true))
                }
                .minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }
            if (debit != null) {
                promotePlatformEmail(debit, sourceKey, source, text, timestamp, a.fund, a.orderId)
                return@withTransaction false
            }
            val category = Categorizer.merchantKey(a.fund)?.let { rules.get(it)?.category } ?: MonthOverview.INVESTMENTS
            val id = txns.insert(
                Txn(
                    amountPaise = a.amountPaise,
                    isIncome = false,
                    timestamp = timestamp,
                    merchant = a.fund,
                    category = category,
                    needsReview = false,
                    accountId = null,
                    mode = PaymentMode.OTHER.name,
                    source = source,
                    sourceKey = sourceKey,
                    reference = a.orderId.orEmpty(),
                    rawText = text,
                ),
            )
            id > 0
        }

    /**
     * The fund purchase recorded from a units-allocated email, still without a bank account, that
     * a bank debit of [amountPaise] at [timestamp] paid for (allotted from a day before the debit
     * to 5 days after it).
     */
    private suspend fun allotmentPaidBy(amountPaise: Long, timestamp: Long, text: String): Txn? =
        txns.findDebitsBetween(FundAllotments.minAllotmentFor(amountPaise), amountPaise, timestamp - DAY, timestamp + 5 * DAY)
            .filter { it.accountId == null && it.source == Sources.EMAIL && FundAllotments.paidBy(it.amountPaise, amountPaise) && isPlatformPurchase(it.rawText) }
            .filter { mayBeSameHolder(it.rawText, text) }
            // A broker top-up is paid only by a payment to that broker, of the same amount.
            .filter { BrokerTopUps.parse(it.rawText)?.let { t -> t.amountPaise == amountPaise && BrokerTopUps.paysBroker(text) } ?: true }
            .minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }

    /** The fund or bond a bank debit bought, when a platform's purchase email was matched to it. */
    private suspend fun allottedFund(t: Txn): String? =
        if (t.isIncome) null else txns.getMatchesFor(t.id).firstNotNullOfOrNull {
            FundAllotments.parse(it.text)?.fund ?: FundOrders.parse(it.text)?.fund ?: BondPlatformEmails.parsePurchase(it.text)?.product
                ?: BrokerTopUps.parse(it.text)?.name
        }

    /**
     * A bill-payment app's confirmation (CRED) that a card's bill was paid: recorded as the card's
     * payment received (Credit Card Bill), so the Card bills screen sees the bill paid even when the
     * card issuer sends no email of its own and the paying bank's alert is missing. If the card's
     * own payment-received alert is already recorded (same card and amount, within 3 days), it is
     * that payment and nothing is added.
     */
    private suspend fun ingestCardPayment(c: CardPaymentConfirmation, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
        db.withTransaction {
            val card = accounts.findAlias(c.bank, c.cardLast4, AccountKinds.CREDIT_CARD)?.let { accounts.get(it.accountId) }
                ?: accounts.find(c.bank, c.cardLast4, AccountKinds.CREDIT_CARD)
                ?: getOrCreateAccount(c.bank, c.cardLast4, AccountKinds.CREDIT_CARD, null)
            if (card.ownership == Ownership.NOT_MINE) return@withTransaction false
            val same = txns.findNear(c.amountPaise, true, timestamp - CARD_PAYMENT_WINDOW, timestamp + CARD_PAYMENT_WINDOW)
                .firstOrNull { it.accountId == card.id && it.sourceKey != sourceKey }
            if (same != null) {
                txns.addMatch(SourceMatch(sourceKey, same.id, source, text))
                return@withTransaction false
            }
            val id = txns.insert(
                Txn(
                    amountPaise = c.amountPaise,
                    isIncome = true,
                    timestamp = timestamp,
                    merchant = "Card bill paid via CRED",
                    category = Categorizer.CARD_BILL,
                    needsReview = false,
                    accountId = card.id,
                    mode = PaymentMode.UPI.name,
                    source = source,
                    sourceKey = sourceKey,
                    reference = c.reference.orEmpty(),
                    rawText = text,
                ),
            )
            id > 0
        }

    /** A card payment recorded from a bill-payment app's confirmation, of [amountPaise] to card [accountId], near [timestamp]. */
    private suspend fun confirmedCardPayment(accountId: Long, amountPaise: Long, timestamp: Long): Txn? =
        txns.findNear(amountPaise, true, timestamp - CARD_PAYMENT_WINDOW, timestamp + CARD_PAYMENT_WINDOW)
            .firstOrNull { it.accountId == accountId && CardPaymentConfirmations.parse(it.rawText) != null }

    /**
     * False when two emails greet different people ("Hello Anitha Davis," and "Dear Rahul Johny,"):
     * a family member's fund purchase isn't paid by your bank debit of the same amount. True when
     * either names nobody.
     */
    private fun mayBeSameHolder(a: String, b: String): Boolean {
        val x = holderNames(a)
        val y = holderNames(b)
        return x.isEmpty() || y.isEmpty() || x.any { it in y }
    }

    private fun holderNames(text: String): Set<String> =
        GREETING.find(text)?.groupValues?.get(1)?.lowercase()?.split(Regex("""[\s.]+"""))
            ?.filter { it.length >= 3 && it !in GENERIC_GREETEES }?.toSet().orEmpty()

    /** Order ids (fund order Transaction ID, allotment order id) in a platform email's text. */
    private fun orderIdIn(text: String): String? =
        FundOrders.parse(text)?.reference ?: FundAllotments.parse(text)?.orderId

    /** The transaction that already records platform order [orderId] (its own email, or one matched to it). */
    private suspend fun orderRecordedBy(orderId: String, amountPaise: Long, timestamp: Long): Txn? =
        txns.findDebitsBetween(amountPaise, FundAllotments.maxDebitFor(amountPaise), timestamp - ORDER_WINDOW, timestamp + ORDER_WINDOW)
            .firstOrNull { t -> orderIdIn(t.rawText) == orderId || txns.getMatchesFor(t.id).any { orderIdIn(it.text) == orderId } }

    /**
     * One-time clean-up of fund purchases recorded from platform emails by earlier builds:
     * 1. A platform email paired with a bank debit of someone else (the emails greet different
     *    people, e.g. a family member's Groww SIP and your own Axis debit of the same amount) is
     *    unpaired: it becomes its own purchase again and the debit gets its own payee back.
     * 2. A fund order recorded twice, once from each of its emails (Paytm Money "Order Sent to
     *    AMC" and "Your Investments are successful", same Transaction ID): the copy the user
     *    changed is kept, else the one with a bank account, else the one from the order email.
     *    The other email becomes a match of it; a debit it was paired with by mistake is freed.
     * 3. A freed debit is paired with a purchase still waiting for its bank debit, as on import.
     * The user's categories, payees and notes are kept. Returns how many were fixed.
     */
    suspend fun mergeDuplicatePlatformOrders(): Int = db.withTransaction {
        var fixed = 0
        val freed = LinkedHashSet<Long>()

        // 1. Pairings across different people.
        for (t in txns.getBySource(Sources.EMAIL)) {
            if (t.isIncome || t.accountId == null) continue
            if (isPlatformPurchase(t.rawText)) {
                // A purchase whose bank alert (someone else's) was merged into it: the alert is
                // its own payment again, and pairs with the right purchase if there is one.
                for (m in txns.getMatchesFor(t.id)) {
                    if (isPlatformEmail(m.text) || mayBeSameHolder(t.rawText, m.text)) continue
                    txns.deleteMatch(m.sourceKey)
                    txns.update((txns.get(t.id) ?: t).copy(accountId = null, mode = PaymentMode.OTHER.name))
                    ingestMessage(m.text, TransactionParser.knownSenderOf(m.text), t.timestamp, m.source, m.sourceKey, ignoreRead = true)
                    fixed++
                }
                continue
            }
            if (isPlatformEmail(t.rawText)) continue
            for (m in txns.getMatchesFor(t.id)) {
                if (!isPlatformPurchase(m.text) || mayBeSameHolder(t.rawText, m.text)) continue
                txns.deleteMatch(m.sourceKey)
                restorePayee(t.id, m.text)
                val again = FundAllotments.parse(m.text)?.let { Triple(it.amountPaise, it.fund, it.orderId) }
                    ?: FundOrders.parse(m.text)?.let { Triple(it.amountPaise, it.fund, it.reference) }
                if (again != null) ingestPlatformPurchase(again.first, again.second, again.third, m.text, t.timestamp, m.source, m.sourceKey)
                else BondPlatformEmails.parsePurchase(m.text)?.let { ingestBondPurchase(it, m.text, t.timestamp, m.source, m.sourceKey) }
                freed += t.id
                fixed++
            }
        }

        // 2. One order, two emails.
        data class Holder(val txn: Txn, val matchKey: String?, val text: String)
        val holders = HashMap<String, MutableList<Holder>>()
        for (t in txns.getBySource(Sources.EMAIL)) {
            if (t.isIncome) continue
            orderIdIn(t.rawText)?.let { holders.getOrPut(it) { mutableListOf() } += Holder(t, null, t.rawText) }
            for (m in txns.getMatchesFor(t.id)) orderIdIn(m.text)?.let { holders.getOrPut(it) { mutableListOf() } += Holder(t, m.sourceKey, m.text) }
        }
        for ((_, list) in holders) {
            if (list.map { it.txn.id }.distinct().size < 2) continue
            val keep = list.sortedWith(
                compareByDescending<Holder> { it.txn.userSet }
                    .thenByDescending { it.txn.accountId != null }
                    .thenByDescending { FundOrders.isOrderSent(it.text) }
                    .thenBy { it.txn.id },
            ).first().txn
            for (h in list) {
                val t = txns.get(h.txn.id) ?: continue
                if (t.id == keep.id) continue
                if (h.matchKey != null) {
                    // A bank debit paired with this order's other email by mistake.
                    val m = txns.getMatch(h.matchKey) ?: continue
                    txns.deleteMatch(m.sourceKey)
                    txns.addMatch(m.copy(txnId = keep.id))
                    restorePayee(t.id, m.text)
                    freed += t.id
                    fixed++
                    continue
                }
                // A purchase made from the order's other email: dropped, unless it holds something
                // the kept one can't take (a different choice of the user, or its own bank account).
                if (t.userSet && keep.userSet && t.category != keep.category) continue
                val kept = txns.get(keep.id) ?: continue
                if (t.accountId != null && kept.accountId != null) continue
                for (m in txns.getMatchesFor(t.id)) { txns.deleteMatch(m.sourceKey); txns.addMatch(m.copy(txnId = kept.id)) }
                txns.delete(t.id)
                txns.addMatch(SourceMatch(t.sourceKey, kept.id, t.source, t.rawText))
                txns.update(
                    kept.copy(
                        accountId = kept.accountId ?: t.accountId,
                        mode = if (kept.accountId == null && t.accountId != null) t.mode else kept.mode,
                        note = kept.note.ifBlank { t.note },
                        merchant = if (!kept.merchantSet && t.merchantSet) t.merchant else kept.merchant,
                        merchantSet = kept.merchantSet || t.merchantSet,
                    ),
                )
                fixed++
            }
        }

        // 3. Freed debits pay for a purchase still waiting for its bank debit.
        for (id in freed) {
            val d = txns.get(id) ?: continue
            if (d.userSet || d.accountId == null || allottedFund(d) != null) continue
            val p = allotmentPaidBy(d.amountPaise, d.timestamp, d.rawText) ?: continue
            for (m in txns.getMatchesFor(d.id)) { txns.deleteMatch(m.sourceKey); txns.addMatch(m.copy(txnId = p.id)) }
            txns.delete(d.id)
            txns.addMatch(SourceMatch(d.sourceKey, p.id, d.source, d.rawText))
            txns.update(p.copy(accountId = d.accountId, mode = d.mode, note = p.note.ifBlank { d.note }))
            fixed++
        }
        fixed
    }

    /** A debit named after a fund by [platformText]'s pairing gets its own payee back, unless the user renamed it. */
    private suspend fun restorePayee(id: Long, platformText: String) {
        val t = txns.get(id) ?: return
        if (t.merchantSet) return
        val fund = allottedFundFromText(platformText) ?: BondPlatformEmails.parsePurchase(platformText)?.product
        if (fund != null && !t.merchant.equals(fund, ignoreCase = true)) return
        val own = allottedFund(t) ?: TransactionParser.parse(t.rawText, TransactionParser.knownSenderOf(t.rawText))?.merchant ?: return
        txns.update(t.copy(merchant = own))
    }

    private fun allottedFundFromText(text: String): String? =
        FundAllotments.parse(text)?.fund ?: FundOrders.parse(text)?.fund

    /** The broker top-up email this debit was matched with, if any. */
    private suspend fun topUpOf(t: Txn): BrokerTopUp? =
        if (t.isIncome) null else BrokerTopUps.parse(t.rawText) ?: txns.getMatchesFor(t.id).firstNotNullOfOrNull { BrokerTopUps.parse(it.text) }

    /**
     * A broker's top-up email (Paytm Money funds added, or failed). A successful one is money put
     * into stocks or ETFs: an Investments debit. A failed one means the bank debit, if any, comes
     * back: own money moving (Self Transfer), not spending. If the bank's UPI debit to the broker
     * (same amount, within a day; the account the email names first) is already recorded, it is
     * that payment: the email becomes its record (see [promotePlatformEmail]), recategorized unless
     * the user set it, and nothing is added. Otherwise a successful one is recorded without an
     * account until the bank alert arrives (see [allotmentPaidBy]), and so is a failed one for 2
     * days; an older failed one with no debit moved no money.
     */
    private suspend fun ingestTopUp(t: BrokerTopUp, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
        db.withTransaction {
            val category = if (t.failed) Categorizer.SELF_TRANSFER else MonthOverview.INVESTMENTS
            val candidates = txns.findDebitsBetween(t.amountPaise, t.amountPaise, timestamp - DAY, timestamp + DAY)
                .filter {
                    it.sourceKey != sourceKey && it.accountId != null && BrokerTopUps.paysBroker("${it.merchant} ${it.rawText}") &&
                        allottedFund(it) == null && !isPlatformEmail(it.rawText)
                }
            // The email may name the bank account paid from (a failed top-up does): that account's debit first.
            val fromAccount = t.fromAccountLast4?.let { last4 ->
                candidates.filter { c -> c.accountId?.let { accounts.get(it) }?.last4 == last4 }
            }.orEmpty()
            val debit = fromAccount.ifEmpty { candidates }.minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }
            if (debit != null) {
                promotePlatformEmail(debit, sourceKey, source, text, timestamp, t.name, t.reference)
                txns.get(debit.id)?.let { d ->
                    if (!d.userSet && (d.category != category || d.needsReview)) txns.update(d.copy(category = category, needsReview = false))
                }
                return@withTransaction false
            }
            // A failed top-up whose bank debit hasn't arrived within 2 days (an old email read again)
            // moved no money: nothing to add. A recent one waits for its debit.
            if (t.failed && now() - timestamp > 2 * DAY) return@withTransaction false
            val id = txns.insert(
                Txn(
                    amountPaise = t.amountPaise,
                    isIncome = false,
                    timestamp = timestamp,
                    merchant = t.name,
                    category = category,
                    needsReview = false,
                    accountId = null,
                    mode = PaymentMode.UPI.name,
                    source = source,
                    sourceKey = sourceKey,
                    reference = t.reference.orEmpty(),
                    rawText = text,
                ),
            )
            id > 0
        }

    /**
     * Makes a platform's purchase email (Paytm Money order, Groww allotment, Wint Wealth purchase,
     * broker top-up) the record of a payment whose bank debit [debit] was recorded first, so a
     * purchase looks the same whichever email arrived first: the row keeps its id, account, mode,
     * category and the user's edits, and takes the platform email's text, date and order id; the
     * bank alert is kept as a match of it.
     */
    private suspend fun promotePlatformEmail(
        debit: Txn, sourceKey: String, source: String, text: String, timestamp: Long, name: String, reference: String?,
    ) {
        txns.deleteMatch(sourceKey)
        txns.addMatch(SourceMatch(debit.sourceKey, debit.id, debit.source, debit.rawText))
        txns.update(
            debit.copy(
                sourceKey = sourceKey,
                source = source,
                rawText = text,
                timestamp = if (debit.userSet) debit.timestamp else timestamp,
                merchant = if (debit.merchantSet) debit.merchant else name,
                reference = reference?.takeIf { it.isNotBlank() } ?: debit.reference,
            ),
        )
    }

    /**
     * One-time clean-up: a fund, bond or broker purchase whose bank debit was recorded before the
     * platform's email (so the bank alert was its record, and the platform email only a match)
     * gets the platform email as its record, like the ones whose email came first. A Paytm Money
     * "Order Sent to AMC" is preferred over its later "Investments are successful". Returns how
     * many were changed.
     */
    suspend fun promotePlatformEmails(): Int = db.withTransaction {
        var fixed = 0
        for (t in txns.getBySource(Sources.EMAIL)) {
            if (t.isIncome || t.accountId == null || isPlatformEmail(t.rawText)) continue
            val m = txns.getMatchesFor(t.id)
                .filter { isPlatformPurchase(it.text) && mayBeSameHolder(t.rawText, it.text) }
                .sortedWith(compareByDescending<SourceMatch> { FundOrders.isOrderSent(it.text) }.thenBy { it.sourceKey })
                .firstOrNull() ?: continue
            val name = FundOrders.parse(m.text)?.fund ?: FundAllotments.parse(m.text)?.fund
                ?: BondPlatformEmails.parsePurchase(m.text)?.product ?: BrokerTopUps.parse(m.text)?.name ?: continue
            val reference = orderIdIn(m.text) ?: BondPlatformEmails.parsePurchase(m.text)?.orderId ?: BrokerTopUps.parse(m.text)?.reference
            // The platform email's own date isn't stored with a match: the row keeps the debit's.
            promotePlatformEmail(t, m.sourceKey, m.source, m.text, t.timestamp, name, reference)
            fixed++
        }
        fixed
    }

    private fun isPlatformPurchase(text: String) =
        FundAllotments.isAllotment(text) || FundOrders.parse(text) != null || BondPlatformEmails.parsePurchase(text) != null ||
            BrokerTopUps.parse(text) != null

    /** Text of a platform email (fund allotment, bond purchase or payout) rather than a bank alert. */
    private fun isPlatformEmail(text: String) =
        FundAllotments.isAllotment(text) || FundOrders.parse(text) != null || BondPlatformEmails.isBondEmail(text) ||
            BrokerTopUps.parse(text) != null || CardPaymentConfirmations.parse(text) != null

    /**
     * A bond platform purchase (Wint Wealth SIP instalment or completed order). The SIP's payment
     * email and its settlement email a few days later report the same purchase: the second one is
     * matched to the first (same bond and amount within 10 days). Otherwise it is recorded like a
     * fund allotment (see [ingestPlatformPurchase]).
     */
    private suspend fun ingestBondPurchase(p: BondPlatformEmails.Purchase, text: String, timestamp: Long, source: String, sourceKey: String): Boolean {
        val earlier = db.withTransaction {
            txns.findDebitsBetween(p.amountPaise, p.amountPaise, timestamp - 10 * DAY, timestamp + 10 * DAY)
                .firstOrNull { t ->
                    t.sourceKey != sourceKey && (
                        BondPlatformEmails.parsePurchase(t.rawText)?.product.equals(p.product, ignoreCase = true) ||
                            txns.getMatchesFor(t.id).any { BondPlatformEmails.parsePurchase(it.text)?.product.equals(p.product, ignoreCase = true) }
                        )
                }
                ?.also { txns.addMatch(SourceMatch(sourceKey, it.id, source, text)) }
        }
        if (earlier != null) return false
        return ingestPlatformPurchase(p.amountPaise, p.product, p.orderId, text, timestamp, source, sourceKey)
    }

    /**
     * A bond payout: the interest (after TDS) is income, named after the bond. Principal repaid with
     * it is the user's own money coming back, recorded as a separate Investments credit (not income).
     */
    private suspend fun ingestBondPayout(p: BondPlatformEmails.Payout, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
        db.withTransaction {
            fun payout(amount: Long, category: String, key: String) = Txn(
                amountPaise = amount,
                isIncome = true,
                timestamp = timestamp,
                merchant = p.product,
                category = category,
                needsReview = false,
                accountId = null,
                mode = PaymentMode.OTHER.name,
                source = source,
                sourceKey = key,
                rawText = text,
            )
            val rule = Categorizer.merchantKey(p.product)?.let { rules.get(it)?.category }
            val id = txns.insert(payout(p.interestPaise, rule ?: Categorizer.INTEREST, sourceKey))
            val principalKey = "$sourceKey#principal"
            if (p.principalPaise > 0 && !messageAlreadyImported(principalKey)) {
                txns.insert(payout(p.principalPaise, MonthOverview.INVESTMENTS, principalKey))
            }
            id > 0
        }

    /**
     * A units-allocated email (Groww SIP or one-time purchase) is an Investments debit named after
     * the fund. If the bank's debit for it is already recorded (Investments, same amount or a little
     * stamp duty more, from 5 days before to a day after), it is that payment: the debit is named
     * after the fund instead and nothing is added. Otherwise the email is the transaction, with no
     * account until a bank alert for it arrives (see [allotmentPaidBy]).
     */
    private suspend fun ingestAllotment(a: FundAllotment, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
        db.withTransaction {
            val debit = txns.findDebitsBetween(a.amountPaise, FundAllotments.maxDebitFor(a.amountPaise), timestamp - 5 * DAY, timestamp + DAY)
                .filter { it.sourceKey != sourceKey && it.accountId != null && it.category == MonthOverview.INVESTMENTS && allottedFund(it) == null }
                .minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }
            if (debit != null) {
                txns.addMatch(SourceMatch(sourceKey, debit.id, source, text))
                if (!debit.merchantSet) txns.update(debit.copy(merchant = a.fund))
                return@withTransaction false
            }
            val category = Categorizer.merchantKey(a.fund)?.let { rules.get(it)?.category } ?: MonthOverview.INVESTMENTS
            val id = txns.insert(
                Txn(
                    amountPaise = a.amountPaise,
                    isIncome = false,
                    timestamp = timestamp,
                    merchant = a.fund,
                    category = category,
                    needsReview = false,
                    accountId = null,
                    mode = PaymentMode.OTHER.name,
                    source = source,
                    sourceKey = sourceKey,
                    reference = a.orderId.orEmpty(),
                    rawText = text,
                ),
            )
            id > 0
        }

    /**
     * The fund purchase recorded from a units-allocated email, still without a bank account, that
     * a bank debit of [amountPaise] at [timestamp] paid for (allotted from a day before the debit
     * to 5 days after it).
     */
    private suspend fun allotmentPaidBy(amountPaise: Long, timestamp: Long): Txn? =
        txns.findDebitsBetween(FundAllotments.minAllotmentFor(amountPaise), amountPaise, timestamp - DAY, timestamp + 5 * DAY)
            .filter { it.accountId == null && it.source == Sources.EMAIL && FundAllotments.paidBy(it.amountPaise, amountPaise) && FundAllotments.isAllotment(it.rawText) }
            .minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }

    /** The fund a bank debit bought, when a units-allocated email was matched to it. */
    private suspend fun allottedFund(t: Txn): String? =
        if (t.isIncome) null else txns.getMatchesFor(t.id).firstNotNullOfOrNull { FundAllotments.parse(it.text)?.fund }

    /**
     * Money moved between the user's own accounts is a transfer, not income or spending: marks the
     * debit and the matching credit (same amount, another of the user's accounts) as Self Transfer.
     * Deposits into a savings account match within 3 days; other transfers must be bank transfers
     * (UPI/IMPS/NEFT/RTGS) within 2 hours, so unrelated same-amount payments aren't paired.
     */
    private suspend fun linkSelfTransfer(t: Txn) {
        if (t.userSet) return
        if (linkCardPayment(t)) return
        if (t.accountId == null || t.category in Categorizer.NON_SPEND_CATEGORIES) return
        val all = accounts.getAll()
        val savingsIds = all.filter { it.isSavings }.map { it.id }.toSet()
        val notMine = all.filter { it.ownership == Ownership.NOT_MINE }.map { it.id }.toSet()
        if (t.accountId in notMine) return
        // Card spends are expenses; only a card's payment-received credit pairs (as a bill payment).
        val cardIds = all.filter { it.kind == AccountKinds.CREDIT_CARD }.map { it.id }.toSet()
        if (t.accountId in cardIds) return
        // A bill paid from an app's balance is spending, never one side of a transfer.
        val receiptIds = all.filter { it.bank == TransactionParser.AMAZON_PAY && it.kind == AccountKinds.WALLET }.map { it.id }.toSet()
        if (t.accountId in receiptIds) return
        val near = txns.findNear(t.amountPaise, !t.isIncome, t.timestamp - 3 * DAY, t.timestamp + 3 * DAY)
            .filter {
                !it.userSet && it.accountId != null && it.accountId != t.accountId && it.accountId !in notMine && it.accountId !in cardIds && it.accountId !in receiptIds &&
                    it.category !in Categorizer.NON_SPEND_CATEGORIES
            }
        val match = near.filter { other ->
            val credit = if (t.isIncome) t else other
            val gap = kotlin.math.abs(other.timestamp - t.timestamp)
            if (credit.accountId in savingsIds) {
                true
            } else {
                gap <= 2 * 60 * 60 * 1000L && t.mode in TRANSFER_MODES && other.mode in TRANSFER_MODES
            }
        }.minByOrNull { kotlin.math.abs(it.timestamp - t.timestamp) }
        val isSavingsDeposit = t.isIncome && t.accountId in savingsIds
        if (match == null && !isSavingsDeposit) return
        txns.update(t.copy(category = Categorizer.SELF_TRANSFER, needsReview = false))
        match?.let { txns.update(it.copy(category = Categorizer.SELF_TRANSFER, needsReview = false)) }
    }

    /**
     * Paying your own credit card from your bank account is a card bill payment, not a self
     * transfer: the card's "payment received" credit and the bank debit of the same amount
     * (within 3 days, since cards post payments late) are both marked Credit Card Bill.
     * Returns true when [t] was handled as one side of a card payment.
     */
    private suspend fun linkCardPayment(t: Txn): Boolean {
        val accountId = t.accountId ?: return false
        val all = accounts.getAll().associateBy { it.id }
        val own = all[accountId] ?: return false
        if (own.ownership == Ownership.NOT_MINE) return false
        val isCardCredit = t.isIncome && own.kind == AccountKinds.CREDIT_CARD
        val isBankDebit = !t.isIncome && own.kind == AccountKinds.BANK
        if (!isCardCredit && !isBankDebit) return false
        // The card side must be a recognised card payment (not a refund or cashback on the card).
        if (isCardCredit && t.category != Categorizer.CARD_BILL) return false
        val match = txns.findNear(t.amountPaise, !t.isIncome, t.timestamp - 3 * DAY, t.timestamp + 3 * DAY)
            .filter { other ->
                if (other.userSet) return@filter false
                val acc = other.accountId?.let { all[it] } ?: return@filter false
                acc.ownership != Ownership.NOT_MINE &&
                    if (isCardCredit) acc.kind == AccountKinds.BANK
                    else acc.kind == AccountKinds.CREDIT_CARD && other.category == Categorizer.CARD_BILL
            }
            .minByOrNull { kotlin.math.abs(it.timestamp - t.timestamp) }
            ?: return t.category == Categorizer.CARD_BILL
        for (x in listOf(t, match)) {
            if (x.category != Categorizer.CARD_BILL || x.needsReview) {
                txns.update(x.copy(category = Categorizer.CARD_BILL, needsReview = false))
            }
        }
        return true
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

    private suspend fun categorize(parsed: ParsedTransaction, text: String, account: Account? = null): Pair<String, Boolean> {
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
    private fun isFromAccountProvider(p: ParsedTransaction) = p.bank != null || p.accountLast4 != null

    /**
     * The same payment reported twice: by another source or sender (e.g. the bank and a UPI app),
     * or the same text stored twice. Two different alerts from one sender for the same amount are kept.
     */
    private suspend fun findDuplicate(p: ParsedTransaction, accountId: Long?, timestamp: Long, source: String, sourceKey: String, text: String): Txn? {
        val window = 30 * 60 * 1000L
        txns.findNear(p.amountPaise, p.type == TxnType.CREDIT, timestamp - window, timestamp + window)
            .firstOrNull { c -> c.sourceKey != sourceKey && isSamePayment(c, accountId, source, sourceKey, text) }
            ?.let { return it }
        // A bill-pay app's receipt and the bank or card alert for the same bill: one payment.
        val receiptIds = appReceiptAccountIds()
        return txns.findNear(p.amountPaise, p.type == TxnType.CREDIT, timestamp - RECEIPT_WINDOW, timestamp + RECEIPT_WINDOW)
            .filter { it.sourceKey != sourceKey }
            .firstOrNull { c -> p.isAppReceipt != (c.accountId in receiptIds) }
    }

    /**
     * One-time clean-up: Gmail transactions stored twice for one payment before alerts in two
     * mailboxes were matched (e.g. a card holder's "your add-on made a transaction" email and the
     * add-on holder's own alert). Each pair becomes one transaction: the copy whose category the
     * user set, else the first stored. A renamed payee, a note or an account on the other copy is
     * carried over. When the user set different categories on both copies, both are left for them.
     * The removed email is remembered as a match, so it isn't added again. Returns how many
     * duplicates were removed.
     */
    suspend fun mergeDuplicateEmailTransactions(): Int = db.withTransaction {
        var removed = 0
        val gone = HashSet<Long>()
        val window = 30 * 60 * 1000L
        for (t in txns.getBySource(Sources.EMAIL).sortedBy { it.id }) {
            if (t.id in gone || t.rawText.isBlank()) continue
            val twin = txns.findNear(t.amountPaise, t.isIncome, t.timestamp - window, t.timestamp + window)
                .filter { it.id < t.id && it.id !in gone && it.source == Sources.EMAIL && it.sourceKey != t.sourceKey && it.rawText.isNotBlank() }
                .firstOrNull { c -> isSamePayment(c, t.accountId, t.source, t.sourceKey, t.rawText) }
                ?: continue
            if (twin.userSet && t.userSet && twin.category != t.category) continue
            val (keep, drop) = if (t.userSet && !twin.userSet) t to twin else twin to t
            var kept = keep.copy(note = keep.note.ifBlank { drop.note })
            if (drop.merchantSet && !keep.merchantSet) kept = kept.copy(merchant = drop.merchant, merchantSet = true)
            if (keep.accountId == null && drop.accountId != null) kept = kept.copy(accountId = drop.accountId, mode = drop.mode)
            if (kept != keep) txns.update(kept)
            for (m in txns.getMatchesFor(drop.id)) { txns.deleteMatch(m.sourceKey); txns.addMatch(m.copy(txnId = keep.id)) }
            txns.delete(drop.id)
            txns.addMatch(SourceMatch(drop.sourceKey, keep.id, drop.source, drop.rawText))
            gone += drop.id
            removed++
        }
        removed
    }

    /** Wallets that stand for a bill-pay app's receipts (Amazon Pay). */
    private suspend fun appReceiptAccountIds(): Set<Long> =
        accounts.getAll().filter { it.bank == TransactionParser.AMAZON_PAY && it.kind == AccountKinds.WALLET }.map { it.id }.toSet()

    private suspend fun isSamePayment(c: Txn, accountId: Long?, source: String, sourceKey: String, text: String): Boolean {
        if (normalizeText(c.rawText) == normalizeText(text) && c.rawText.isNotBlank()) return true
        // Alerts that carry their own debit time ("01-12-26 06:57:55") are separate payments when
        // the times differ, e.g. several same-amount SIP debits a few seconds apart.
        val ownTime = TIME_IN_TEXT.find(text)?.value
        val otherTime = TIME_IN_TEXT.find(c.rawText)?.value
        if (ownTime != null && otherTime != null && ownTime != otherTime) return false
        val sameAccount = c.accountId == accountId || c.accountId == null || accountId == null
        // Alerts that give the payment's date and time to the minute, in any format, are the same
        // payment when those match: e.g. a card holder's "your add-on made a transaction ... on
        // 2026-12-08 15:50:59" and the add-on holder's own "your payment on 08-12-2026 at 03:50 PM",
        // each arriving in its own Gmail account. The two may name different cards of one bank (the
        // main card, unnumbered, and the add-on's number).
        val ownMinute = minuteIn(text)
        val otherMinute = minuteIn(c.rawText)
        if (ownMinute != null && otherMinute != null && kotlin.math.abs(ownMinute - otherMinute) <= 1 &&
            (sameAccount || accounts.get(c.accountId!!)?.bank == accounts.get(accountId!!)?.bank)
        ) {
            return true
        }
        val otherSender = c.source != source || (source == Sources.SMS && senderOf(c.sourceKey) != senderOf(sourceKey))
        return sameAccount && otherSender
    }

    /**
     * Finds the user's own account for a message.
     * - No number: the bank's only numbered account of that kind. With none numbered yet, the bank's
     *   unnumbered account (e.g. a card whose alerts never show its number). With several, none,
     *   since we can't tell which one it was (no catch-all "HDFC A/c" mixing them).
     * - No bank (a UPI app's alert, e.g. SBI Pay about an HDFC account): the one account with that
     *   number, else none.
     */
    private suspend fun accountFor(p: ParsedTransaction): Account? {
        if (p.bank == null && p.accountLast4 == null) return null
        val kind = when (p.accountKind) {
            AccountKind.CREDIT_CARD -> AccountKinds.CREDIT_CARD
            AccountKind.WALLET -> AccountKinds.WALLET
            AccountKind.BANK -> AccountKinds.BANK
        }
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

    /**
     * Gmail is the only source now (Johny, 2026-12-08): removes the transactions imported from SMS.
     * - An SMS transaction that Gmail also reported becomes that email's transaction, keeping
     *   everything the user changed (category, note, payee). Its text is the email's when known;
     *   otherwise the next Gmail sync fills it in.
     * - One Gmail never reported is deleted. If the user had edited it and an email transaction
     *   was stored separately for the same payment, the edit moves to that one.
     * Manual entries, CSV imports, accounts, budgets and payee rules are kept. Returns how many
     * SMS transactions were deleted.
     */
    suspend fun removeSmsData(): Int = db.withTransaction {
        var deleted = 0
        val emails = txns.getBySource(Sources.EMAIL).toMutableList()
        for (s in txns.getBySource(Sources.SMS)) {
            val match = txns.getMatchesFor(s.id).firstOrNull { it.source == Sources.EMAIL && !txns.existsSourceKey(it.sourceKey) }
            if (match != null) {
                var e = s.copy(source = Sources.EMAIL, sourceKey = match.sourceKey, rawText = match.text.ifBlank { s.rawText })
                if (!s.userSet && match.text.isNotBlank()) {
                    TransactionParser.parse(match.text, TransactionParser.knownSenderOf(match.text))
                        ?.takeIf { it.amountPaise == s.amountPaise }
                        ?.let { p ->
                            e = e.copy(merchant = p.merchant?.takeIf { it.isNotBlank() } ?: s.merchant, reference = s.reference.ifBlank { p.reference.orEmpty() })
                            if (s.needsReview || s.merchant.isBlank()) {
                                val (category, confident) = categorize(p, match.text)
                                e = e.copy(category = category, needsReview = !confident)
                            }
                        }
                }
                txns.deleteMatch(match.sourceKey)
                txns.update(e)
                continue
            }
            if (s.userSet || s.note.isNotBlank()) {
                val twin = emails.filter { c ->
                    c.amountPaise == s.amountPaise && c.isIncome == s.isIncome && !c.userSet &&
                        kotlin.math.abs(c.timestamp - s.timestamp) <= 6 * 60 * 60 * 1000L && sameAccount(c.accountId, s.accountId)
                }.singleOrNull()
                if (twin != null) {
                    val carried = twin.copy(
                        category = if (s.userSet) s.category else twin.category,
                        needsReview = if (s.userSet) false else twin.needsReview,
                        userSet = s.userSet,
                        note = twin.note.ifBlank { s.note },
                    )
                    txns.update(carried)
                    emails.remove(twin)
                }
            }
            txns.delete(s.id)
            deleted++
        }
        txns.deleteMatchesOfMissingTxns()
        deleted
    }

    /**
     * The same account, or the same bank's card/account where one alert didn't give the number
     * (e.g. Scapia SMS have no card digits, its emails do).
     */
    private suspend fun sameAccount(a: Long?, b: Long?): Boolean {
        if (a == b || a == null || b == null) return true
        val x = accounts.get(a) ?: return false
        val y = accounts.get(b) ?: return false
        return x.bank == y.bank && x.kind == y.kind && (x.last4.isBlank() || y.last4.isBlank())
    }

    /**
     * One-time clean-up of Gmail imports after parser fixes: re-reads each stored alert email, drops
     * the ones that turn out not to be transactions (offers, notices, vouchers), and corrects the
     * direction, merchant, card number and category of the rest. Anything the user set is kept.
     */
    suspend fun repairEmailTransactions(): Int = db.withTransaction {
        var changed = 0
        for (t in txns.getBySource(Sources.EMAIL)) {
            if (t.rawText.isBlank()) continue
            // A fund or bond platform's email isn't a bank alert: nothing to repair.
            if (isPlatformEmail(t.rawText)) continue
            // The sender isn't stored for emails; the alert text names the bank (or the app).
            val p = TransactionParser.parse(t.rawText, TransactionParser.knownSenderOf(t.rawText))
            // The payee as parsed now, unless the user renamed it or a fund order named the fund.
            val merchant = if (t.merchantSet || FundOrders.namesAFund(t.merchant)) t.merchant else allottedFund(t) ?: p?.merchant.orEmpty()
            if (t.userSet) {
                // The user's category stays; only a payee read wrongly before is fixed.
                if (p != null && p.amountPaise == t.amountPaise && merchant != t.merchant) { txns.update(t.copy(merchant = merchant)); changed++ }
                continue
            }
            if (p == null) { txns.delete(t.id); changed++; continue }
            val current = t.accountId?.let { accounts.get(it) }
            // Move it only when the email clearly names another account (e.g. a card's last digits
            // instead of its first ones); otherwise keep the account found with the sender's help.
            val account = if (p.bank != null && p.accountLast4 != null &&
                (current == null || (current.last4 != p.accountLast4 && current.kind != AccountKinds.CASH))
            ) accountFor(p) ?: current else current
            if (account?.ownership == Ownership.NOT_MINE) { txns.delete(t.id); changed++; continue }
            var updated = t.copy(
                accountId = account?.id,
                isIncome = p.type == TxnType.CREDIT,
                mode = p.mode.name,
                merchant = merchant,
            )
            val (category, confident) = categorize(p, t.rawText, account)
            // Pairings found by matching both sides (self transfers, card bills) are kept, except a
            // card spend that was paired as a transfer.
            val cardSpendAsTransfer = account?.kind == AccountKinds.CREDIT_CARD && p.type == TxnType.DEBIT &&
                t.category in setOf(Categorizer.SELF_TRANSFER, Categorizer.TRANSFERS)
            val directionChanged = updated.isIncome != t.isIncome
            if (t.category !in Categorizer.NON_SPEND_CATEGORIES || cardSpendAsTransfer || directionChanged) {
                updated = updated.copy(category = category, needsReview = !confident)
            }
            if (updated != t) { txns.update(updated); changed++ }
        }
        for (t in txns.getBySource(Sources.EMAIL)) linkSelfTransfer(t)
        for (a in accounts.getEmpty()) {
            if (a.name == defaultAccountName(a.bank, a.last4, a.kind)) accounts.delete(a.id)
        }
        changed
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

    suspend fun setOwnership(account: Account, ownership: Int) {
        val fresh = accounts.get(account.id) ?: return
        accounts.update(fresh.copy(ownership = ownership))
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
     * Reads the stored statements again with the current parser (bank, card, dates, amount), then
     * merges ones that turn out to be the same bill. The user's marks are kept: a merged bill is
     * paid if either was marked paid, and keeps an amount the user entered.
     */
    suspend fun repairStatements() = db.withTransaction {
        val zone = ZoneId.systemDefault()
        val all = statements.getAll().filter { st ->
            // Reward points statements and the like, recorded by an earlier build.
            val drop = StatementParser.isNotACardBill(st.rawText) && !st.userPaid && st.userTotalPaise == null
            if (drop) { statements.delete(st.id); markEmailRead(st.sourceKey) }
            !drop
        }
        val fixed = all.map { st ->
            val near = if (st.statementDate > 0) LocalDate.ofEpochDay(st.statementDate) else LocalDate.now(zone)
            val p = StatementParser.parse(st.rawText, null, near) ?: return@map st
            val bank = p.bank ?: st.bank.ifEmpty { null }
            val last4 = p.cardLast4 ?: st.last4.ifEmpty { null }
            val card = cardAccountFor(bank, last4)
            st.copy(
                accountId = card?.id ?: st.accountId,
                bank = bank.orEmpty(),
                last4 = last4.orEmpty(),
                statementDate = p.statementDate?.toEpochDay() ?: st.statementDate,
                dueDate = p.dueDate?.toEpochDay() ?: st.dueDate,
                totalDuePaise = p.totalDuePaise ?: st.totalDuePaise,
            ).also { if (it != st) statements.update(it) }
        }
        val kept = ArrayList<CardStatement>()
        for (st in fixed.sortedBy { it.id }) {
            val same = kept.indexOfFirst { k -> sameBill(k, st.accountId, st.bank, st.last4, st.statementDate, st.dueDate, st.totalDuePaise) }
            if (same < 0) { kept += st; continue }
            val k = kept[same]
            val merged = k.copy(
                userPaid = k.userPaid || st.userPaid,
                userTotalPaise = k.userTotalPaise ?: st.userTotalPaise,
                totalDuePaise = k.totalDuePaise ?: st.totalDuePaise,
                dueDate = k.dueDate ?: st.dueDate,
                notifiedBefore = k.notifiedBefore || st.notifiedBefore,
                notifiedDue = k.notifiedDue || st.notifiedDue,
            )
            kept[same] = merged
            statements.update(merged)
            // The duplicate's email stays known as a statement, so it isn't read as new again.
            statements.delete(st.id)
            markEmailRead(st.sourceKey)
        }
    }

    /**
     * Whether [s] is the same bill as the one described: the same card, and the same statement
     * date or due date. A replaced card's bill can come under both the old and new number, so the
     * same bank with the same due date and the same amount is the same bill too.
     */
    private fun sameBill(s: CardStatement, accountId: Long?, bank: String, last4: String, statementDay: Long, dueDay: Long?, total: Long?): Boolean {
        val sameCard = if (s.accountId != null || accountId != null) s.accountId == accountId else s.bank == bank && s.last4 == last4
        val sameCycle = kotlin.math.abs(s.statementDate - statementDay) <= 3 || (dueDay != null && s.dueDate == dueDay)
        if (sameCard && sameCycle) return true
        return bank.isNotEmpty() && s.bank == bank && dueDay != null && s.dueDate == dueDay && total != null && s.totalDuePaise == total
    }

    /** Whether the email [key] was recorded as a statement, or as a transaction. */
    suspend fun statementKnown(key: String) = statements.getByKey(key) != null
    suspend fun isTransaction(key: String) = txns.existsSourceKey(key)

    /** The user's credit card that a statement is for: by its last digits, else the bank's only card. */
    private suspend fun cardAccountFor(bank: String?, last4: String?): Account? {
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
        private const val SHORT_EMAIL_TEXT = 200

        private const val DAY = 24 * 60 * 60 * 1000L
        /** How far apart a bill-payment app's confirmation and the card's own payment-received alert can be. */
        private const val CARD_PAYMENT_WINDOW = 3 * DAY
        private val GREETING = Regex("""\b(?:hello|hi|dear)\s+([A-Za-z][A-Za-z.]*(?:\s+[A-Za-z][A-Za-z.]*){0,3})\s*,""", RegexOption.IGNORE_CASE)
        private val GENERIC_GREETEES = setOf("customer", "sir", "madam", "user", "investor", "valued", "cardholder", "card", "member", "there")
        /** How far apart a fund order's two platform emails can be. */
        private const val ORDER_WINDOW = 15 * DAY
        /** How far apart a bill-pay app's receipt and the bank's alert for that bill can be. */
        private const val RECEIPT_WINDOW = 2 * 60 * 60 * 1000L
        private val RECHECKED_CATEGORIES = setOf(Categorizer.CARD_BILL, Categorizer.SELF_TRANSFER, "Investments")
        private val WHITESPACE = Regex("""\s+""")
        private val TIME_IN_TEXT = Regex("""\b\d{1,2}:\d{2}:\d{2}\b""")
        private val ISO_DATE_TIME = Regex("""\b(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})\b""")
        private val DATE_AT_TIME = Regex("""\b(\d{2})-(\d{2})-(\d{4})\s+at\s+(\d{1,2}):(\d{2})\s*([ap]m)\b""", RegexOption.IGNORE_CASE)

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
        private val TRANSFER_MODES = setOf("UPI", "IMPS", "NEFT", "RTGS", "NET_BANKING", "OTHER")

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
