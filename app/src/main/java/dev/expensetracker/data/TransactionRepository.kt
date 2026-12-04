package dev.expensetracker.data

import androidx.room.withTransaction
import dev.expensetracker.parser.AccountKind
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.parser.CsvRecord
import dev.expensetracker.parser.ParsedTransaction
import dev.expensetracker.parser.TransactionParser
import dev.expensetracker.parser.TxnType
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.YearMonth

class TransactionRepository(private val db: AppDatabase) {
    private val accounts = db.accountDao()
    private val txns = db.txnDao()
    private val rules = db.merchantRuleDao()

    val allAccounts = accounts.observeAll()
    val needsReview = txns.observeNeedsReview()
    val needsReviewCount = txns.observeNeedsReviewCount()

    fun month(month: YearMonth) = txns.observeBetween(month.startMillis(), month.plusMonths(1).startMillis())
    fun observe(id: Long) = txns.observe(id)

    suspend fun messageAlreadyImported(sourceKey: String) = txns.existsSourceKey(sourceKey)

    /**
     * Parses a bank SMS/email and stores it. Returns true when a new transaction was added.
     * Skips non-transactions, messages seen before, and the same payment reported by both SMS and email.
     */
    suspend fun ingestMessage(text: String, sender: String?, timestamp: Long, source: String, sourceKey: String): Boolean {
        if (txns.existsSourceKey(sourceKey)) return false
        val parsed = TransactionParser.parse(text, sender) ?: return false
        return db.withTransaction {
            val account = accountFor(parsed)
            if (parsed.reference != null && txns.existsReference(parsed.reference!!, parsed.amountPaise)) return@withTransaction false
            val window = 30 * 60 * 1000L
            if (txns.findNear(parsed.amountPaise, parsed.type == TxnType.CREDIT, account?.id, timestamp - window, timestamp + window, source).isNotEmpty()) {
                return@withTransaction false
            }
            val (category, confident) = categorize(parsed, text)
            txns.insert(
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
            ) > 0
        }
    }

    private suspend fun categorize(parsed: ParsedTransaction, text: String): Pair<String, Boolean> {
        Categorizer.merchantKey(parsed.merchant)?.let { key ->
            rules.get(key)?.let { return it.category to true }
        }
        val guess = Categorizer.categorize(parsed, text)
        return guess.category to guess.confident
    }

    private suspend fun accountFor(p: ParsedTransaction): Account? {
        if (p.bank == null && p.accountLast4 == null) return null
        val kind = if (p.accountKind == AccountKind.CREDIT_CARD) AccountKinds.CREDIT_CARD else AccountKinds.BANK
        return getOrCreateAccount(p.bank.orEmpty(), p.accountLast4.orEmpty(), kind, null)
    }

    suspend fun getOrCreateAccount(bank: String, last4: String, kind: String, name: String?): Account {
        accounts.find(bank, last4, kind)?.let { return it }
        val label = name?.takeIf { it.isNotBlank() } ?: defaultAccountName(bank, last4, kind)
        accounts.insert(Account(name = label, bank = bank, last4 = last4, kind = kind))
        return accounts.find(bank, last4, kind)!!
    }

    suspend fun cashAccount(): Account = accounts.cash() ?: getOrCreateAccount("", "", AccountKinds.CASH, "Cash")

    suspend fun renameAccount(account: Account, name: String) = accounts.update(account.copy(name = name))

    suspend fun addManual(amountPaise: Long, isIncome: Boolean, category: String, merchant: String, note: String, accountId: Long?, timestamp: Long) {
        txns.insert(
            Txn(
                amountPaise = amountPaise, isIncome = isIncome, timestamp = timestamp, merchant = merchant,
                category = category, needsReview = false, accountId = accountId ?: cashAccount().id,
                mode = if (accountId == null) "CASH" else "OTHER", source = Sources.MANUAL,
                sourceKey = "manual:${System.currentTimeMillis()}:${(0..Int.MAX_VALUE).random()}", note = note,
            ),
        )
    }

    /**
     * Sets a category and marks it reviewed. With [rememberForMerchant], future transactions from the
     * same merchant get this category, and other pending ones from it are resolved too.
     */
    suspend fun setCategory(id: Long, category: String, rememberForMerchant: Boolean) = db.withTransaction {
        val t = txns.get(id) ?: return@withTransaction
        txns.update(t.copy(category = category, needsReview = false))
        val key = Categorizer.merchantKey(t.merchant)
        if (rememberForMerchant && key != null) {
            rules.upsert(MerchantRule(key, category))
            txns.getNeedsReview()
                .filter { Categorizer.merchantKey(it.merchant) == key && it.isIncome == t.isIncome }
                .forEach { txns.update(it.copy(category = category, needsReview = false)) }
        }
    }

    suspend fun update(txn: Txn) = txns.update(txn)
    suspend fun delete(id: Long) = txns.delete(id)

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
            if (txns.existsSourceKey(key)) continue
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
                ),
            )
            if (id > 0) added++
        }
        added
    }

    companion object {
        fun defaultAccountName(bank: String, last4: String, kind: String): String {
            val what = when (kind) {
                AccountKinds.CREDIT_CARD -> "Card"
                AccountKinds.CASH -> return "Cash"
                else -> "A/c"
            }
            val b = bank.ifBlank { "Unknown bank" }
            return if (last4.isBlank()) "$b $what" else "$b $what ••$last4"
        }
    }
}

fun YearMonth.startMillis(): Long = atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
