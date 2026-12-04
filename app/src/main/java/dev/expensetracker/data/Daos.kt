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

    @Query("SELECT * FROM accounts WHERE kind = 'CASH' LIMIT 1")
    suspend fun cash(): Account?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(account: Account): Long

    @Update
    suspend fun update(account: Account)
}

@Dao
interface TxnDao {
    @Transaction
    @Query("SELECT * FROM transactions WHERE timestamp >= :from AND timestamp < :to ORDER BY timestamp DESC")
    fun observeBetween(from: Long, to: Long): Flow<List<TxnWithAccount>>

    @Transaction
    @Query("SELECT * FROM transactions WHERE needsReview = 1 ORDER BY timestamp DESC")
    fun observeNeedsReview(): Flow<List<TxnWithAccount>>

    @Query("SELECT COUNT(*) FROM transactions WHERE needsReview = 1")
    fun observeNeedsReviewCount(): Flow<Int>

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

    /** Possible duplicates: same amount and direction on the same account close in time (e.g. SMS + email for one payment). */
    @Query(
        """SELECT * FROM transactions WHERE amountPaise = :amount AND isIncome = :isIncome
           AND ((:accountId IS NULL AND accountId IS NULL) OR accountId = :accountId)
           AND timestamp BETWEEN :from AND :to AND source != :source"""
    )
    suspend fun findNear(amount: Long, isIncome: Boolean, accountId: Long?, from: Long, to: Long, source: String): List<Txn>

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE reference = :ref AND amountPaise = :amount AND reference != '')")
    suspend fun existsReference(ref: String, amount: Long): Boolean

    @Query("SELECT * FROM transactions WHERE needsReview = 1")
    suspend fun getNeedsReview(): List<Txn>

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
