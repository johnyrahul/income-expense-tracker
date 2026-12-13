package dev.expensetracker.data

import androidx.room.withTransaction
import dev.expensetracker.data.TransactionRepository.Companion.DAY
import dev.expensetracker.data.TransactionRepository.Companion.RECEIPT_WINDOW
import dev.expensetracker.data.TransactionRepository.Companion.TIME_IN_TEXT
import dev.expensetracker.data.TransactionRepository.Companion.TRANSFER_MODES
import dev.expensetracker.data.TransactionRepository.Companion.minuteIn
import dev.expensetracker.data.TransactionRepository.Companion.normalizeText
import dev.expensetracker.data.TransactionRepository.Companion.senderOf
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
import dev.expensetracker.parser.ParsedTransaction
import dev.expensetracker.parser.PaymentMode
import dev.expensetracker.parser.PlatformEmail
import dev.expensetracker.parser.PlatformEmails
import dev.expensetracker.parser.StatementParser
import dev.expensetracker.parser.TransactionParser
import dev.expensetracker.parser.TxnType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/*
 * Telling when two alerts are one payment (duplicates across mailboxes and apps), and pairing
 * both sides of a self transfer or a card bill payment.
 */

/**
 * Money moved between the user's own accounts is a transfer, not income or spending: marks the
 * debit and the matching credit (same amount, another of the user's accounts) as Self Transfer.
 * Deposits into a savings account match within 3 days; other transfers must be bank transfers
 * (UPI/IMPS/NEFT/RTGS) within 2 hours, so unrelated same-amount payments aren't paired.
 */
internal suspend fun TransactionRepository.linkSelfTransfer(t: Txn) {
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
 * The user changed whose account [accountId] is.
 * - Now someone else's: a self transfer whose only other side was on this account is really a
 *   payment to (or money from) that person, so it is categorised again like any other alert
 *   (payee rules included). Deposits into a savings account and the user's own choices stay.
 * - Now the user's again: its alerts pair with the user's other accounts as usual.
 * Nothing else changes, so marking an account never touches unrelated transactions.
 */
internal suspend fun TransactionRepository.recheckTransfersAfterOwnership(accountId: Long, wasNotMine: Boolean, nowNotMine: Boolean) {
    if (wasNotMine == nowNotMine) return
    if (!nowNotMine) {
        for (t in txns.getOn(accountId)) txns.get(t.id)?.let { linkSelfTransfer(it) }
        return
    }
    val all = accounts.getAll()
    val notMine = all.filter { it.ownership == Ownership.NOT_MINE }.map { it.id }.toSet()
    val savingsIds = all.filter { it.isSavings && it.ownership != Ownership.NOT_MINE }.map { it.id }.toSet()
    val byId = all.associateBy { it.id }
    for (t in txns.getOn(accountId)) {
        if (t.category != Categorizer.SELF_TRANSFER) continue
        val partners = txns.findNear(t.amountPaise, !t.isIncome, t.timestamp - 3 * DAY, t.timestamp + 3 * DAY)
            .filter { !it.userSet && it.category == Categorizer.SELF_TRANSFER && it.accountId != null && it.accountId !in notMine }
        for (o in partners) {
            if (o.isIncome && o.accountId in savingsIds) continue
            // Still one side of a transfer with another of the user's accounts: keep it.
            val stillPaired = txns.findNear(o.amountPaise, !o.isIncome, o.timestamp - 3 * DAY, o.timestamp + 3 * DAY).any {
                it.id != t.id && it.accountId != null && it.accountId != o.accountId && it.accountId !in notMine &&
                    it.category == Categorizer.SELF_TRANSFER
            }
            if (stillPaired) continue
            val p = TransactionParser.parse(o.rawText, TransactionParser.knownSenderOf(o.rawText)) ?: continue
            val (category, confident) = categorize(p, o.rawText, o.accountId?.let { byId[it] })
            if (category != o.category) txns.update(o.copy(category = category, needsReview = !confident))
        }
        // Its own side too, so it can pair again if the user changes their mind.
        if (t.userSet) continue
        val p = TransactionParser.parse(t.rawText, TransactionParser.knownSenderOf(t.rawText)) ?: continue
        val (category, confident) = categorize(p, t.rawText, byId[accountId])
        if (category != t.category) txns.update(t.copy(category = category, needsReview = !confident))
    }
}

/**
 * Paying your own credit card from your bank account is a card bill payment, not a self
 * transfer: the card's "payment received" credit and the bank debit of the same amount
 * (within 3 days, since cards post payments late) are both marked Credit Card Bill.
 * Returns true when [t] was handled as one side of a card payment.
 */
internal suspend fun TransactionRepository.linkCardPayment(t: Txn): Boolean {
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
 * The same payment reported twice: by another source or sender (e.g. the bank and a UPI app),
 * or the same text stored twice. Two different alerts from one sender for the same amount are kept.
 */
internal suspend fun TransactionRepository.findDuplicate(p: ParsedTransaction, accountId: Long?, timestamp: Long, source: String, sourceKey: String, text: String): Txn? {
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

/** Wallets that stand for a bill-pay app's receipts (Amazon Pay). */
internal suspend fun TransactionRepository.appReceiptAccountIds(): Set<Long> =
    accounts.getAll().filter { it.bank == TransactionParser.AMAZON_PAY && it.kind == AccountKinds.WALLET }.map { it.id }.toSet()

internal suspend fun TransactionRepository.isSamePayment(c: Txn, accountId: Long?, source: String, sourceKey: String, text: String): Boolean {
    if (normalizeText(c.rawText) == normalizeText(text) && c.rawText.isNotBlank()) return true
    // A card's "success notification for Standing Instruction" email repeats the charge its own
    // transaction alert already reported (e.g. ICICI's "Info: WWW AIRTEL IN SI" alert, then
    // "successfully processed your payment ... towards Airtel"). It has no time of its own, so
    // it is the same payment as a card alert for that amount near it on the same card. Two SI emails are not
    // matched to each other, and the SI email stays the record when no card alert came.
    if (isStandingInstructionNotice(text) != isStandingInstructionNotice(c.rawText) &&
        c.accountId != null && c.accountId == accountId
    ) {
        return true
    }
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

private val STANDING_INSTRUCTION_NOTICE = Regex("""success\s+notification\s+for\s+standing\s+instructions?""", RegexOption.IGNORE_CASE)

internal fun isStandingInstructionNotice(text: String): Boolean = STANDING_INSTRUCTION_NOTICE.containsMatchIn(text)

/**
 * The same account, or the same bank's card/account where one alert didn't give the number
 * (e.g. Scapia SMS have no card digits, its emails do).
 */
internal suspend fun TransactionRepository.sameAccount(a: Long?, b: Long?): Boolean {
    if (a == b || a == null || b == null) return true
    val x = accounts.get(a) ?: return false
    val y = accounts.get(b) ?: return false
    return x.bank == y.bank && x.kind == y.kind && (x.last4.isBlank() || y.last4.isBlank())
}
