package dev.expensetracker.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object AccountKinds {
    const val BANK = "BANK"
    const val CREDIT_CARD = "CREDIT_CARD"
    const val CASH = "CASH"
    /** Prepaid FASTag or wallet. */
    const val WALLET = "WALLET"
}

/** Whether a detected account is the user's own. */
object Ownership {
    /** Found in messages, not confirmed yet. Counted until the user says otherwise. */
    const val UNKNOWN = 0
    const val MINE = 1
    /** Someone else's (e.g. a family member's alerts on this phone): ignored and left out of totals. */
    const val NOT_MINE = 2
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
    /**
     * A savings/investment account the user only pays into (e.g. Sukanya Samriddhi, PPF).
     * Deposits are transfers between the user's own accounts, not income or spending.
     */
    @ColumnInfo(defaultValue = "0") val isSavings: Boolean = false,
    /** One of [Ownership]. */
    @ColumnInfo(defaultValue = "0") val ownership: Int = Ownership.UNKNOWN,
    /**
     * The category every spend on this account gets, set by the user (e.g. Fuel for a fuel
     * co-branded credit card): no guessing and no review. Null = categorise each spend.
     */
    val defaultCategory: String? = null,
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
    /**
     * The user chose this category (review, details, a payee rule, a manual entry or a backup).
     * Updates, repairs and re-scans never change it.
     */
    @ColumnInfo(defaultValue = "0") val userSet: Boolean = false,
    /** The user renamed the payee. Updates, repairs and re-scans keep their name. */
    @ColumnInfo(defaultValue = "0") val merchantSet: Boolean = false,
)

/** Messages whose transaction the user deleted, so re-scans never bring them back. */
/**
 * A message from one source that turned out to be a payment already recorded from another
 * (e.g. the Gmail alert for a payment first seen by SMS). It isn't stored as a transaction;
 * this records that it was seen, so SMS and Gmail coverage can be compared.
 */
@Entity(tableName = "source_matches")
data class SourceMatch(
    @PrimaryKey val sourceKey: String,
    val txnId: Long,
    val source: String,
    /** The matching message's text (an email shown on the transaction in place of its SMS). */
    @ColumnInfo(defaultValue = "''") val text: String = "",
)

@Entity(tableName = "deleted_sources")
data class DeletedSource(@PrimaryKey val sourceKey: String)

/**
 * Remembers that an account key (bank + last digits + kind) was merged into another account,
 * so future messages with that key land in the merged account.
 */
@Entity(tableName = "account_aliases", primaryKeys = ["bank", "last4", "kind"])
data class AccountAlias(
    val bank: String,
    val last4: String,
    val kind: String,
    val accountId: Long,
)

/** The latest message seen for an account, to help the user recognise it. */
data class AccountSample(val accountId: Long, val rawText: String)

/** Number of transactions on an account (null = no account). */
data class AccountCount(val accountId: Long?, val n: Int)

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

/**
 * A monthly spending limit for a category. [month] is "YYYY-MM" for one month only, or "" for
 * every month (a month-specific limit wins over the every-month one).
 */
@Entity(tableName = "budgets", primaryKeys = ["month", "category"])
data class Budget(
    val month: String,
    val category: String,
    val amountPaise: Long,
)

/**
 * An alert email the app has already downloaded and parsed, whether or not it was a transaction
 * (offers and OTPs match the search too). Later syncs skip it without downloading it again.
 *
 * Its subject, sender, time and squeezed body text are kept too, so the one-time passes after a
 * parser fix read it again from here instead of downloading it from Gmail. Emails read by older
 * builds have no text ([body] is null) and are downloaded once more when a pass needs them.
 */
@Entity(tableName = "read_emails")
data class ReadEmail(
    @PrimaryKey val sourceKey: String,
    val readAt: Long,
    val subject: String? = null,
    val sender: String? = null,
    @ColumnInfo(defaultValue = "0") val receivedAt: Long = 0,
    /** Body text with whitespace squeezed, cut to GmailImporter.STORED_BODY_CHARS. */
    val body: String? = null,
)

/**
 * A credit card statement read from email: what is owed and by when. Never a transaction.
 * Dates are epoch days. [userPaid] and [userTotalPaise] are the user's own and are never undone.
 */
@Entity(tableName = "card_statements", indices = [androidx.room.Index(value = ["sourceKey"], unique = true)])
data class CardStatement(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceKey: String,
    /** The card's account, when it could be told. */
    val accountId: Long?,
    val bank: String,
    val last4: String,
    val statementDate: Long,
    val dueDate: Long?,
    /** Total due from the email; null when the email doesn't say. */
    val totalDuePaise: Long?,
    val rawText: String,
    @ColumnInfo(defaultValue = "0") val userPaid: Boolean = false,
    /** The amount the user entered for a statement whose email had none. */
    val userTotalPaise: Long? = null,
    @ColumnInfo(defaultValue = "0") val notifiedBefore: Boolean = false,
    @ColumnInfo(defaultValue = "0") val notifiedDue: Boolean = false,
) {
    val total: Long? get() = userTotalPaise ?: totalDuePaise
}

/**
 * What the on-device AI said about a transaction. It only ever suggests: the user decides.
 *
 * [held] = it looked like an offer, ad or reminder rather than a real payment, so it is left out
 * of every total and waits in Needs review until the user taps "It's real" (held = false, kept)
 * or "Not a transaction" (the transaction is deleted and never imported again).
 * [category] is a suggested category, shown until the user accepts or dismisses it ([settled]).
 */
@Entity(
    tableName = "ai_checks",
    foreignKeys = [ForeignKey(entity = Txn::class, parentColumns = ["id"], childColumns = ["txnId"], onDelete = ForeignKey.CASCADE)],
)
data class AiCheck(
    @PrimaryKey val txnId: Long,
    /** One of [AiVerdicts]. */
    val verdict: String,
    /** One line on why, from the model. */
    val reason: String,
    val category: String? = null,
    @ColumnInfo(defaultValue = "0") val held: Boolean = false,
    /** The user answered the suggestion (accepted, dismissed or said it's real). */
    @ColumnInfo(defaultValue = "0") val settled: Boolean = false,
    val checkedAt: Long,
)

object AiVerdicts {
    const val REAL = "REAL"
    const val OFFER = "OFFER"
    const val UNSURE = "UNSURE"
}
