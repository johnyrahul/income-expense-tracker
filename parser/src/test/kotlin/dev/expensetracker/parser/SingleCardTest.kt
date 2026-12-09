package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleCardTest {
    private fun check(text: String, sender: String?) = TransactionParser.parse(text, sender)!!.let { TransactionParser.isSingleCardAlert(text, it) }

    @Test fun scapiaCardAlertsAreOneCard() {
        val text = "Your transaction was successful. Your payment on 02-12-2026 at 02:11 PM using your Scapia Federal RuPay Credit Card " +
            "ending in 1959 has been successfully processed. Amount ₹406.00 Merchant Swiggy Not you? Head to Support on the Scapia app."
        val p = TransactionParser.parse(text, "scapiacards@federalbank.co.in")!!
        assertEquals(AccountKind.CREDIT_CARD, p.accountKind)
        assertEquals("Federal", p.bank)
        assertTrue(TransactionParser.isSingleCardAlert(text, p))
        assertTrue(check("₹150.00 spent by Priya at CAFE using their add-on Scapia Federal Credit Card. View more details on the Scapia app - Federal Bank", null))
    }

    @Test fun payingScapiaFromABankIsNotACardAlert() {
        assertFalse(check("Sent Rs.15088.42 From HDFC Bank A/C *5000 To Scapia On 25/11/26 Ref 433812345678 Not You? Call 18002586161", "alerts@hdfcbank.net"))
        assertFalse(check("Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON on 2026-12-02. Avl Lmt: Rs.85,000.00", "alerts@hdfcbank.net"))
    }
}
