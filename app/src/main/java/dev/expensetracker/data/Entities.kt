package dev.expensetracker.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object AccountKinds {
    const val BANK = "BANK"
    const val CREDIT_CARD = "CREDIT_CARD"
    const val CASH = "CASH"
}

object Sources {
    const val SMS = "SMS"
    const val EMAIL = "EMAIL"
    const val MANUAL = "MANUAL"
    const val IMPORT = "IMPORT"
}

@Entity(
    tableName = "accounts",
    indices = [Index(value = ["bank", "last4", "kind"], unique = true)],
)
data class Account(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Display name; the user can rename it. */
    val name: String,
    val bank: String,
    /** Last digits of the account/card number, "" when unknown. */
    val last4: String,
    val kind: String,
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(entity = Account::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [
        Index("timestamp"),
        Index("accountId"),
        Index(value = ["sourceKey"], unique = true),
    ],
)
data class Txn(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Paise. Always positive; direction is [isIncome]. */
    val amountPaise: Long,
    val isIncome: Boolean,
    val timestamp: Long,
    val merchant: String,
    val category: String,
    /** True when the category was a guess the user should confirm. */
    val needsReview: Boolean,
    val accountId: Long?,
    val mode: String,
    /** One of [Sources]. */
    val source: String,
    /** Unique per original message, so the same SMS/email is never imported twice. */
    val sourceKey: String,
    val reference: String = "",
    val note: String = "",
    val rawText: String = "",
)

/** The user's category choice for a merchant, applied to future transactions from it. */
@Entity(tableName = "merchant_rules")
data class MerchantRule(
    @PrimaryKey val merchantKey: String,
    val category: String,
)

/** A transaction joined with its account, for display. */
data class TxnWithAccount(
    @androidx.room.Embedded val txn: Txn,
    @androidx.room.Relation(parentColumn = "accountId", entityColumn = "id")
    val account: Account?,
)
