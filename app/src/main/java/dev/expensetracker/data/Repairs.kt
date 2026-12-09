package dev.expensetracker.data

import androidx.room.withTransaction
import dev.expensetracker.data.TransactionRepository.Companion.defaultAccountName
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
 * One-time clean-ups run after parser fixes (see [dev.expensetracker.data.Maintenance]). Each keeps
 * everything the user set (userSet, merchantSet, deleted transactions).
 */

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
suspend fun TransactionRepository.mergeDuplicatePlatformOrders(): Int = db.withTransaction {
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

/**
 * One-time clean-up: a fund, bond or broker purchase whose bank debit was recorded before the
 * platform's email (so the bank alert was its record, and the platform email only a match)
 * gets the platform email as its record, like the ones whose email came first. A Paytm Money
 * "Order Sent to AMC" is preferred over its later "Investments are successful". Returns how
 * many were changed.
 */
suspend fun TransactionRepository.promotePlatformEmails(): Int = db.withTransaction {
    var fixed = 0
    for (t in txns.getBySource(Sources.EMAIL)) {
        if (t.isIncome || t.accountId == null || isPlatformEmail(t.rawText)) continue
        val m = txns.getMatchesFor(t.id)
            .filter { isPlatformPurchase(it.text) && mayBeSameHolder(t.rawText, it.text) }
            .sortedWith(compareByDescending<SourceMatch> { FundOrders.isOrderSent(it.text) }.thenBy { it.sourceKey })
            .firstOrNull() ?: continue
        val email = PlatformEmails.recognize(m.text)?.takeIf { it.isPurchase } ?: continue
        val name = email.name
        val reference = email.reference
        // The platform email's own date isn't stored with a match: the row keeps the debit's.
        promotePlatformEmail(t, m.sourceKey, m.source, m.text, t.timestamp, name, reference)
        fixed++
    }
    fixed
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
suspend fun TransactionRepository.mergeDuplicateEmailTransactions(): Int = db.withTransaction {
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
suspend fun TransactionRepository.removeSmsData(): Int = db.withTransaction {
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
 * One-time clean-up of Gmail imports after parser fixes: re-reads each stored alert email, drops
 * the ones that turn out not to be transactions (offers, notices, vouchers), and corrects the
 * direction, merchant, card number and category of the rest. Anything the user set is kept.
 */
suspend fun TransactionRepository.repairEmailTransactions(): Int = db.withTransaction {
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
        val singleCard = p.bank != null && TransactionParser.isSingleCardAlert(t.rawText, p)
        val account = if (singleCard && current?.kind != AccountKinds.CASH) {
            accountFor(p, t.rawText) ?: current
        } else if (p.bank != null && p.accountLast4 != null &&
            (current == null || (current.last4 != p.accountLast4 && current.kind != AccountKinds.CASH))
        ) accountFor(p, t.rawText) ?: current else current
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

/**
 * Reads the stored statements again with the current parser (bank, card, dates, amount), then
 * merges ones that turn out to be the same bill. The user's marks are kept: a merged bill is
 * paid if either was marked paid, and keeps an amount the user entered.
 */
suspend fun TransactionRepository.repairStatements() = db.withTransaction {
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
 * Scapia is one card per person, but its emails show different digits (virtual, physical, add-on,
 * reissued card), and each became its own card. Moves every card entry that a Scapia alert named
 * into the bank's one card (no digits): those digits are that card's, so the entry's other alerts
 * (refunds, surcharge waivers, cut-short emails that don't say "Scapia") go with it, keeping the user's ownership, name and default
 * category, and remembers the digits so later alerts land there too. Entries the user marked
 * "not mine" are left alone. Returns how many entries were merged.
 */
internal suspend fun TransactionRepository.mergeSingleCardAccounts(): Int {
    var merged = 0
    for (from in accounts.getAll()) {
        if (from.kind != AccountKinds.CREDIT_CARD || from.last4.isBlank() || from.ownership == Ownership.NOT_MINE) continue
        val onIt = txns.getOn(from.id)
        if (onIt.none { TransactionParser.namesSingleCardProduct(it.rawText) }) continue
        var into = getOrCreateAccount(from.bank, "", from.kind, null)
        if (into.id == from.id) continue
        val keep = into.copy(
            ownership = if (into.ownership == Ownership.UNKNOWN) from.ownership else into.ownership,
            name = if (into.name == defaultAccountName(into.bank, into.last4, into.kind) &&
                from.name != defaultAccountName(from.bank, from.last4, from.kind)
            ) from.name else into.name,
            defaultCategory = into.defaultCategory ?: from.defaultCategory,
        )
        if (keep != into) { accounts.update(keep); into = keep }
        mergeAccounts(from, into)
        merged++
    }
    return merged
}
