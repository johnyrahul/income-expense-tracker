package dev.expensetracker.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions WHERE timestampMillis >= :fromMillis AND timestampMillis < :toMillis ORDER BY timestampMillis DESC")
    fun observeBetween(fromMillis: Long, toMillis: Long): Flow<List<Transaction>>

    @Insert
    suspend fun insert(transaction: Transaction): Long
}
