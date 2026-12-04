package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategorizerTest {
    private fun txn(merchant: String?, type: TxnType = TxnType.DEBIT, mode: PaymentMode = PaymentMode.UPI) =
        ParsedTransaction(10000, type, merchant, null, AccountKind.BANK, null, mode, null, false, null)

    @Test fun merchantKeywordIsConfident() {
        val g = Categorizer.categorize(txn("SWIGGY"), "")
        assertEquals("Food & Dining", g.category)
        assertTrue(g.confident)
    }

    @Test fun personTransferNeedsReview() {
        val g = Categorizer.categorize(txn("RAMESH KUMAR"), "trf to RAMESH KUMAR")
        assertEquals(Categorizer.TRANSFERS, g.category)
        assertFalse(g.confident)
    }

    @Test fun unknownUpiPayeeNeedsReview() {
        val g = Categorizer.categorize(txn("paytmqr28100505010"), "paid to paytmqr28100505010")
        assertFalse(g.confident)
    }

    @Test fun unknownMerchantNeedsReview() {
        val g = Categorizer.categorize(txn("XYZ ENTERPRISES", mode = PaymentMode.CARD), "spent at XYZ ENTERPRISES")
        assertEquals(Categorizer.OTHER, g.category)
        assertFalse(g.confident)
    }

    @Test fun keywordMustBeWholeWord() {
        // "ola" must not match "COLA" or "MOTOROLA"
        val g = Categorizer.categorize(txn("MOTOROLA STORE", mode = PaymentMode.CARD), "")
        assertEquals(Categorizer.OTHER, g.category)
    }

    @Test fun salaryCredit() {
        val g = Categorizer.categorize(txn("ACME", TxnType.CREDIT, PaymentMode.NEFT), "credited SALARY FOR NOV")
        assertEquals("Salary", g.category)
    }

    @Test fun merchantKey() {
        assertEquals("amazon pay india", Categorizer.merchantKey("AMAZON  PAY-INDIA"))
    }
}
