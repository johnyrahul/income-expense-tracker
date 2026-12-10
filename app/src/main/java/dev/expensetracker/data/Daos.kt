package dev.expensetracker.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY kind, name")
    fun observeAll(): Flow<List<Account>>

    @Query("SELECT * FROM accounts")
    suspend fun getAll(): List<Account>

    @Query("SELECT * FROM accounts WHERE bank = :bank AND last4 = :last4 AND kind = :kind LIMIT 1")
    suspend fun find(bank: String, last4: String, kind: String): Account?

    @Query("SELECT * FROM accounts WHERE last4 = :last4 AND kind = :kind")
    suspend fun findByLast4(last4: String, kind: String): List<Account>

    @Query("SELECT * FROM accounts WHERE bank = :bank AND kind = :kind AND last4 != ''")
    suspend fun findNumbered(bank: String, kind: String): List<Account>

    @Query("SELECT * FROM accounts WHERE kind = 'CASH' LIMIT 1")
    suspend fun cash(): Account?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(account: Account): Long

    @Update
    suspend fun update(account: Account)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: Long)

    /** Auto-created accounts left with no transactions (never Cash, savings, or ones the user marked mine/not mine or merged into). */
    @Query("SELECT * FROM accounts WHERE kind != 'CASH' AND ownership = 0 AND isSavings = 0 AND id NOT IN (SELECT accountId FROM account_aliases) AND id NOT IN (SELECT DISTINCT accountId FROM transactions WHERE accountId IS NOT NULL)")
    suspend fun getEmpty(): List<Account>

    @Query("SELECT * FROM account_aliases WHERE bank = :bank AND last4 = :last4 AND kind = :kind LIMIT 1")
    suspend fun findAlias(bank: String, last4: String, kind: String): AccountAlias?

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: Long): Account?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlias(alias: AccountAlias)

    @Query("UPDATE account_aliases SET accountId = :into WHERE accountId = :from")
    suspend fun repointAliases(from: Long, into: Long)
}

@Dao
interface TxnDao {
    @Transaction
    @Query(
        """SELECT * FROM transactions WHERE timestamp >= :from AND timestamp < :to
           AND id NOT IN (SELECT txnId FROM ai_checks WHERE held = 1) ORDER BY timestamp DESC"""
    )
    fun observeBetween(from: Long, to: Long): Flow<List<TxnWithAccount>>

    @Transaction
    @Query(
        """SELECT * FROM transactions WHERE needsReview = 1
           AND (accountId IS NULL OR accountId NOT IN (SELECT id FROM accounts WHERE ownership = 2))
           ORDER BY timestamp DESC"""
    )
    fun observeNeedsReview(): Flow<List<TxnWithAccount>>

    @Query(
        """SELECT COUNT(*) FROM transactions WHERE needsReview = 1
           AND (accountId IS NULL OR accountId NOT IN (SELECT id FROM accounts WHERE ownership = 2))"""
    )
    fun observeNeedsReviewCount(): Flow<Int>

    /** Latest message per account (SQLite returns the row holding MAX(timestamp)). */
    @Query("SELECT accountId, rawText, MAX(timestamp) AS ts FROM transactions WHERE accountId IS NOT NULL AND rawText != '' GROUP BY accountId")
    fun observeSamples(): Flow<List<AccountSample>>

    @Transaction
    @Query("SELECT * FROM transactions WHERE id = :id")
    fun observe(id: Long): Flow<TxnWithAccount?>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun get(id: Long): Txn?

    @Transaction
    @Query("SELECT * FROM transactions ORDER BY timestamp")
    suspend fun getAllWithAccounts(): List<TxnWithAccount>

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE sourceKey = :key)")
    suspend fun existsSourceKey(key: String): Boolean

    @Query("SELECT * FROM transactions WHERE sourceKey = :key LIMIT 1")
    suspend fun getBySourceKey(key: String): Txn?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addDeletedSource(source: DeletedSource)

    @Query("SELECT EXISTS(SELECT 1 FROM deleted_sources WHERE sourceKey = :key)")
    suspend fun wasDeleted(key: String): Boolean

    /** Possible duplicates: same amount and direction close in time. */
    @Query(
        """SELECT * FROM transactions WHERE amountPaise = :amount AND isIncome = :isIncome
           AND timestamp BETWEEN :from AND :to"""
    )
    suspend fun findNear(amount: Long, isIncome: Boolean, from: Long, to: Long): List<Txn>

    /** Debits with an amount from [min] to [max] (fund allotments are paid a little stamp duty more). */
    @Query(
        """SELECT * FROM transactions WHERE amountPaise BETWEEN :min AND :max AND isIncome = 0
           AND timestamp BETWEEN :from AND :to ORDER BY timestamp"""
    )
    suspend fun findDebitsBetween(min: Long, max: Long, from: Long, to: Long): List<Txn>

    @Query("SELECT * FROM transactions WHERE accountId = :accountId AND isIncome = 0")
    suspend fun getSpendsOn(accountId: Long): List<Txn>

    @Query("SELECT * FROM transactions WHERE accountId = :accountId")
    suspend fun getOn(accountId: Long): List<Txn>

    @Query("SELECT * FROM transactions WHERE accountId = :accountId AND isIncome = 1")
    suspend fun getIncomeOn(accountId: Long): List<Txn>

    @Query("UPDATE transactions SET accountId = NULL WHERE source = :source")
    suspend fun clearAccounts(source: String)

    @Query("SELECT * FROM transactions WHERE source = :source ORDER BY timestamp, id")
    suspend fun getBySource(source: String): List<Txn>

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE reference = :ref AND amountPaise = :amount AND reference != '')")
    suspend fun existsReference(ref: String, amount: Long): Boolean

    @Query("SELECT * FROM transactions WHERE reference = :ref AND amountPaise = :amount AND reference != '' LIMIT 1")
    suspend fun findByReference(ref: String, amount: Long): Txn?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMatch(match: SourceMatch)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markRead(email: ReadEmail)

    /** Records an email as read with its text, replacing a record of it without text. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRead(email: ReadEmail)

    @Query("SELECT * FROM read_emails WHERE sourceKey = :key")
    suspend fun getRead(key: String): ReadEmail?

    @Query("SELECT EXISTS(SELECT 1 FROM read_emails WHERE sourceKey = :key)")
    suspend fun wasRead(key: String): Boolean

    @Query("DELETE FROM read_emails")
    suspend fun clearRead()

    @Query("SELECT EXISTS(SELECT 1 FROM source_matches WHERE sourceKey = :key)")
    suspend fun wasMatched(key: String): Boolean

    @Query("SELECT * FROM source_matches")
    fun observeMatches(): kotlinx.coroutines.flow.Flow<List<SourceMatch>>

    @Query("SELECT * FROM source_matches WHERE txnId = :txnId")
    fun observeMatchesFor(txnId: Long): Flow<List<SourceMatch>>

    @Query("SELECT * FROM source_matches WHERE sourceKey = :key")
    suspend fun getMatch(key: String): SourceMatch?

    @Query("SELECT * FROM source_matches WHERE txnId = :txnId")
    suspend fun getMatchesFor(txnId: Long): List<SourceMatch>

    @Query("DELETE FROM source_matches WHERE sourceKey = :key")
    suspend fun deleteMatch(key: String)

    @Query("DELETE FROM source_matches WHERE txnId NOT IN (SELECT id FROM transactions)")
    suspend fun deleteMatchesOfMissingTxns()

    @Query("UPDATE source_matches SET text = :text WHERE sourceKey = :key")
    suspend fun setMatchText(key: String, text: String)

    @Query("SELECT * FROM transactions WHERE needsReview = 1")
    suspend fun getNeedsReview(): List<Txn>

    @Query("SELECT accountId, COUNT(*) AS n FROM transactions GROUP BY accountId")
    fun observeCountsByAccount(): Flow<List<AccountCount>>

    @Query("UPDATE transactions SET accountId = :into WHERE accountId = :from")
    suspend fun moveAccount(from: Long, into: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(txn: Txn): Long

    @Update
    suspend fun update(txn: Txn)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface MerchantRuleDao {
    @Query("SELECT * FROM merchant_rules WHERE merchantKey = :key")
    suspend fun get(key: String): MerchantRule?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: MerchantRule)
}

@Dao
interface BudgetDao {
    @Query("SELECT * FROM budgets")
    fun observeAll(): Flow<List<Budget>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(budget: Budget)

    @Query("DELETE FROM budgets WHERE month = :month AND category = :category")
    suspend fun delete(month: String, category: String)
}

@Dao
interface StatementDao {
    @Query("SELECT * FROM card_statements ORDER BY statementDate DESC")
    fun observeAll(): Flow<List<CardStatement>>

    @Query("SELECT * FROM card_statements ORDER BY statementDate DESC")
    suspend fun getAll(): List<CardStatement>

    @Query("SELECT * FROM card_statements WHERE id = :id")
    suspend fun get(id: Long): CardStatement?

    @Query("SELECT * FROM card_statements WHERE sourceKey = :key")
    suspend fun getByKey(key: String): CardStatement?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(statement: CardStatement): Long

    @Update
    suspend fun update(statement: CardStatement)

    @Query("DELETE FROM card_statements WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE card_statements SET accountId = :to WHERE accountId = :from")
    suspend fun moveAccount(from: Long, to: Long)

    /** Card bill payments: debits paying a card, and the cards' payment-received credits. */
    @Transaction
    @Query("SELECT * FROM transactions WHERE category = :cardBill AND timestamp >= :since ORDER BY timestamp")
    fun observeCardPayments(cardBill: String, since: Long): Flow<List<TxnWithAccount>>

    @Transaction
    @Query("SELECT * FROM transactions WHERE category = :cardBill AND timestamp >= :since ORDER BY timestamp")
    suspend fun getCardPayments(cardBill: String, since: Long): List<TxnWithAccount>
}

@Dao
interface AiCheckDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(check: AiCheck)

    @Query("SELECT * FROM ai_checks WHERE txnId = :txnId")
    suspend fun get(txnId: Long): AiCheck?

    @Query("SELECT * FROM ai_checks WHERE txnId = :txnId")
    fun observe(txnId: Long): Flow<AiCheck?>

    @Query("SELECT * FROM ai_checks WHERE settled = 0")
    fun observeOpen(): Flow<List<AiCheck>>

    /** Transactions held back as a likely offer, waiting for the user. */
    @Transaction
    @Query(
        """SELECT * FROM transactions WHERE timestamp >= :from AND timestamp < :to
           AND id IN (SELECT txnId FROM ai_checks WHERE held = 1) ORDER BY timestamp DESC"""
    )
    fun observeHeldBetween(from: Long, to: Long): Flow<List<TxnWithAccount>>

    @Query("UPDATE ai_checks SET held = 0, settled = 1 WHERE txnId = :txnId")
    suspend fun settle(txnId: Long)

    /** Email transactions added after [afterId] that were never checked, newest first. */
    @Query(
        """SELECT * FROM transactions WHERE id > :afterId AND source = 'EMAIL' AND userSet = 0
           AND id NOT IN (SELECT txnId FROM ai_checks) ORDER BY id DESC LIMIT :limit"""
    )
    suspend fun unchecked(afterId: Long, limit: Int): List<Txn>

    @Query("SELECT COALESCE(MAX(id), 0) FROM transactions")
    suspend fun maxTxnId(): Long
}
