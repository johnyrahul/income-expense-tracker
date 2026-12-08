package dev.expensetracker.parser

enum class TxnType { DEBIT, CREDIT }

enum class PaymentMode { UPI, CARD, ATM, NEFT, IMPS, RTGS, NET_BANKING, CHEQUE, OTHER }

enum class AccountKind { BANK, CREDIT_CARD, WALLET }

/**
 * A transaction extracted from a bank SMS or email.
 * Amounts are in paise (1 INR = 100 paise) to avoid floating point errors.
 */
data class ParsedTransaction(
    val amountPaise: Long,
    val type: TxnType,
    val merchant: String?,
    /** Last 4 digits of the account or card, when the alert mentions it. */
    val accountLast4: String?,
    val accountKind: AccountKind,
    /** Short bank name, e.g. "HDFC", when it can be told from the sender or text. */
    val bank: String?,
    val mode: PaymentMode,
    val balancePaise: Long?,
    /** Paying a credit card bill. Not an expense by itself: the card spends were already counted. */
    val isCardBillPayment: Boolean = false,
    val reference: String?,
    /** Mutual fund / SIP purchase: counted as an Investments expense, with no bank account. */
    val isInvestment: Boolean = false,
    /**
     * A bill-pay app's own receipt (Amazon Pay). Counted when nothing else reports the payment (paid
     * from the app's balance); a bank or card alert for the same payment wins.
     */
    val isAppReceipt: Boolean = false,
)

data class CategoryGuess(
    val category: String,
    /** False when the guess is weak and the user should confirm it. */
    val confident: Boolean,
)
