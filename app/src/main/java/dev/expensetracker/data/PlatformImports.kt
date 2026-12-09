package dev.expensetracker.data

import androidx.room.withTransaction
import dev.expensetracker.data.TransactionRepository.Companion.CARD_PAYMENT_WINDOW
import dev.expensetracker.data.TransactionRepository.Companion.DAY
import dev.expensetracker.data.TransactionRepository.Companion.GENERIC_GREETEES
import dev.expensetracker.data.TransactionRepository.Companion.GREETING
import dev.expensetracker.data.TransactionRepository.Companion.ORDER_WINDOW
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
 * Investment platforms' and bill-payment apps' own emails (Groww, Paytm Money, Wint Wealth, CRED):
 * recording them, and pairing them with the bank debit or card credit for the same payment.
 */

/**
 * A fund platform's purchase email (Groww units allocated, Paytm Money order sent to AMC, Wint
 * Wealth bond purchase) is an Investments debit named after
 * the fund. If the bank's debit for it is already recorded (Investments, same amount or a little
 * stamp duty more, from 5 days before to a day after), it is that payment: the email becomes its
 * record (see [promotePlatformEmail]) and nothing is added. Otherwise the email is the transaction, with no
 * account until a bank alert for it arrives (see [allotmentPaidBy]).
 */
internal suspend fun TransactionRepository.ingestPlatformPurchase(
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
internal suspend fun TransactionRepository.allotmentPaidBy(amountPaise: Long, timestamp: Long, text: String): Txn? =
    txns.findDebitsBetween(FundAllotments.minAllotmentFor(amountPaise), amountPaise, timestamp - DAY, timestamp + 5 * DAY)
        .filter { it.accountId == null && it.source == Sources.EMAIL && FundAllotments.paidBy(it.amountPaise, amountPaise) && isPlatformPurchase(it.rawText) }
        .filter { mayBeSameHolder(it.rawText, text) }
        // A broker top-up is paid only by a payment to that broker, of the same amount.
        .filter { BrokerTopUps.parse(it.rawText)?.let { t -> t.amountPaise == amountPaise && BrokerTopUps.paysBroker(text) } ?: true }
        .minByOrNull { kotlin.math.abs(it.timestamp - timestamp) }

/** The fund or bond a bank debit bought, when a platform's purchase email was matched to it. */
internal suspend fun TransactionRepository.allottedFund(t: Txn): String? =
    if (t.isIncome) null else txns.getMatchesFor(t.id).firstNotNullOfOrNull { PlatformEmails.purchasedName(it.text) }

/**
 * A bill-payment app's confirmation (CRED) that a card's bill was paid: recorded as the card's
 * payment received (Credit Card Bill), so the Card bills screen sees the bill paid even when the
 * card issuer sends no email of its own and the paying bank's alert is missing. If the card's
 * own payment-received alert is already recorded (same card and amount, within 3 days), it is
 * that payment and nothing is added.
 */
internal suspend fun TransactionRepository.ingestCardPayment(c: CardPaymentConfirmation, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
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
internal suspend fun TransactionRepository.confirmedCardPayment(accountId: Long, amountPaise: Long, timestamp: Long): Txn? =
    txns.findNear(amountPaise, true, timestamp - CARD_PAYMENT_WINDOW, timestamp + CARD_PAYMENT_WINDOW)
        .firstOrNull { it.accountId == accountId && CardPaymentConfirmations.parse(it.rawText) != null }

/**
 * False when two emails greet different people ("Hello Anitha Davis," and "Dear Rahul Johny,"):
 * a family member's fund purchase isn't paid by your bank debit of the same amount. True when
 * either names nobody.
 */
internal fun TransactionRepository.mayBeSameHolder(a: String, b: String): Boolean {
    val x = holderNames(a)
    val y = holderNames(b)
    return x.isEmpty() || y.isEmpty() || x.any { it in y }
}

internal fun TransactionRepository.holderNames(text: String): Set<String> =
    GREETING.find(text)?.groupValues?.get(1)?.lowercase()?.split(Regex("""[\s.]+"""))
        ?.filter { it.length >= 3 && it !in GENERIC_GREETEES }?.toSet().orEmpty()

/** Order ids (fund order Transaction ID, allotment order id) in a platform email's text. */
internal fun TransactionRepository.orderIdIn(text: String): String? = PlatformEmails.fundOrderId(text)

/** The transaction that already records platform order [orderId] (its own email, or one matched to it). */
internal suspend fun TransactionRepository.orderRecordedBy(orderId: String, amountPaise: Long, timestamp: Long): Txn? =
    txns.findDebitsBetween(amountPaise, FundAllotments.maxDebitFor(amountPaise), timestamp - ORDER_WINDOW, timestamp + ORDER_WINDOW)
        .firstOrNull { t -> orderIdIn(t.rawText) == orderId || txns.getMatchesFor(t.id).any { orderIdIn(it.text) == orderId } }

/** A debit named after a fund by [platformText]'s pairing gets its own payee back, unless the user renamed it. */
internal suspend fun TransactionRepository.restorePayee(id: Long, platformText: String) {
    val t = txns.get(id) ?: return
    if (t.merchantSet) return
    val fund = allottedFundFromText(platformText) ?: BondPlatformEmails.parsePurchase(platformText)?.product
    if (fund != null && !t.merchant.equals(fund, ignoreCase = true)) return
    val own = allottedFund(t) ?: TransactionParser.parse(t.rawText, TransactionParser.knownSenderOf(t.rawText))?.merchant ?: return
    txns.update(t.copy(merchant = own))
}

internal fun TransactionRepository.allottedFundFromText(text: String): String? =
    FundAllotments.parse(text)?.fund ?: FundOrders.parse(text)?.fund

/** The broker top-up email this debit was matched with, if any. */
internal suspend fun TransactionRepository.topUpOf(t: Txn): BrokerTopUp? =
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
internal suspend fun TransactionRepository.ingestTopUp(t: BrokerTopUp, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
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
internal suspend fun TransactionRepository.promotePlatformEmail(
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

internal fun TransactionRepository.isPlatformPurchase(text: String) = PlatformEmails.isPurchase(text)

/** Text of a platform email (fund allotment, bond purchase or payout) rather than a bank alert. */
internal fun TransactionRepository.isPlatformEmail(text: String) = PlatformEmails.isPlatformEmail(text)

/**
 * A bond platform purchase (Wint Wealth SIP instalment or completed order). The SIP's payment
 * email and its settlement email a few days later report the same purchase: the second one is
 * matched to the first (same bond and amount within 10 days). Otherwise it is recorded like a
 * fund allotment (see [ingestPlatformPurchase]).
 */
internal suspend fun TransactionRepository.ingestBondPurchase(p: BondPlatformEmails.Purchase, text: String, timestamp: Long, source: String, sourceKey: String): Boolean {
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
internal suspend fun TransactionRepository.ingestBondPayout(p: BondPlatformEmails.Payout, text: String, timestamp: Long, source: String, sourceKey: String): Boolean =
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
