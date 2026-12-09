package dev.expensetracker.parser

/**
 * A bill-payment app's confirmation that a card bill was paid (CRED "your credit card bill payment
 * was successful ... YES Bank •••• 1234 ... amount paid ₹X"). It is the card's payment received,
 * for when the card issuer doesn't email one (and the paying bank's debit alert may be missing).
 */
data class CardPaymentConfirmation(val bank: String, val cardLast4: String, val amountPaise: Long, val reference: String?)

object CardPaymentConfirmations {

    private val CONFIRMED = Regex("""\bcredit card (?:bill )?payment was successful\b""", RegexOption.IGNORE_CASE)
    private val CARD = Regex("""\b((?:[A-Za-z]+\s+){1,3}?)(?:bank\s+)?[•●*xX]{2,}\s?-?\s?(\d{4})(?!\d)""", RegexOption.IGNORE_CASE)
    private val AMOUNT = Regex("""\bamount paid\s*:?\s*(?:₹|rs\.?|inr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)
    private val UTR = Regex("""\butr\s*(?:no\.?|number)?\s*:?\s*([A-Z0-9]{10,})""", RegexOption.IGNORE_CASE)

    fun parse(text: String): CardPaymentConfirmation? {
        if (!CONFIRMED.containsMatchIn(text)) return null
        val amount = AMOUNT.find(text)?.groupValues?.get(1)?.let(TransactionParser::toPaise)?.takeIf { it > 0 } ?: return null
        val card = CARD.find(text) ?: return null
        val bank = Banks.detect(null, card.value) ?: return null
        return CardPaymentConfirmation(bank, card.groupValues[2], amount, UTR.find(text)?.groupValues?.get(1))
    }
}
