package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardPaymentConfirmationsTest {
    private val cred = "your credit card bill payment was successful. Test, here is your payment confirmation Your credit card payment " +
        "was successful in 5.8 seconds YES Bank •••• 1234 payment details amount paid ₹74,790.31 payment date Dec 04, 2026 credited " +
        "to card Dec 04, 2026 transaction summary Order ID: D6GQ3JD95V5 Payment Method: UPI UTR No.: 6N8EHDAEPRG9TSMPZ1ZJAXHCQ1E63250148 " +
        "note Your bank will consider Dec 04, 2026 as the payment date."

    @Test fun credConfirmationNamesCardAndAmount() {
        val c = CardPaymentConfirmations.parse(cred)!!
        assertEquals("Yes Bank", c.bank)
        assertEquals("1234", c.cardLast4)
        assertEquals(74_790_31L, c.amountPaise)
        assertEquals("6N8EHDAEPRG9TSMPZ1ZJAXHCQ1E63250148", c.reference)
    }

    @Test fun hdfcCardToo() {
        val c = CardPaymentConfirmations.parse(cred.replace("YES Bank •••• 1234", "HDFC Bank •••• 5678").replace("74,790.31", "34,200.00"))!!
        assertEquals("HDFC", c.bank)
        assertEquals("5678", c.cardLast4)
        assertEquals(34_200_00L, c.amountPaise)
    }

    @Test fun billReminderIsNotAPayment() {
        assertNull(CardPaymentConfirmations.parse(
            "Important : New bill for your YES Bank card XXXX-1234 is here. Rahul, your credit card bill for November has been generated " +
                "YES Bank •••• 1234 bill summary total amount due ₹74,790.31 minimum due ₹3,512.22 due date December 10, 2026",
        ))
    }
}
