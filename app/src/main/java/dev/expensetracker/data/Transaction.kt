package dev.expensetracker.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Placeholder schema used to verify the Room setup. The real model (sources, categories,
 * accounts, dedupe keys) will be designed once requirements are agreed.
 */
@Entity(tableName = "transactions")
data class Transaction(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Amount in paise (1 INR = 100 paise). */
    val amountPaise: Long,
    val isIncome: Boolean,
    val description: String,
    val timestampMillis: Long,
)
