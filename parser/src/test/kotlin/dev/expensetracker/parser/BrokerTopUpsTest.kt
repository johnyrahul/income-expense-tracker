package dev.expensetracker.parser

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class BrokerTopUpsTest {
    @Test fun paytmMoneyFundsAdded() {
        val t = BrokerTopUps.parse(
            "Funds Added Successfully – You’re All Set!. ₹10,147.98 Payment successful Hello Test User, Your payment was successful, " +
                "and the funds have been added to your Trading account. ₹10,147.98 added successfully at 25/11/2026 09:56. " +
                "Happy investing with Paytm Money! Reference Number: EQIN202611250000000001 Date: 25 November 2026",
        )!!
        assertEquals(10_147_98L, t.amountPaise)
        assertEquals("Paytm Money trading account", t.name)
        assertEquals("EQIN202611250000000001", t.reference)
        assertEquals(false, t.failed)
    }

    @Test fun paytmMoneyTopUpFailed() {
        val t = BrokerTopUps.parse(
            "Payment to Trading Account Failed – Let’s Try Again. ₹10,147.98 Payment Failed Hello Test User, Unfortunately, your recent " +
                "attempt to add funds was unsuccessful. Your top-up request of ₹10,147.98 has failed at 25/11/2026 09:55. " +
                "Reference Number: EQIN202611250000000002 via UPI © Paytm Money Limited.",
        )!!
        assertEquals(10_147_98L, t.amountPaise)
        assertTrue(t.failed)
        assertEquals("Paytm Money top-up (failed)", t.name)
    }

    @Test fun otherPaytmMoneyMailIsNotATopUp() {
        assertNull(BrokerTopUps.parse("Trade Successful - Consolidated Contract Note. Hello Test User, Your trade(s) have been executed. Paytm Money"))
    }

    @Test fun bankDebitToPaytmMoneyCategorizedAsInvestment() {
        val text = "Rs.10147.98 is debited from your account ending 1111 towards VPA *************.brk@validicici (PAYTM MONEY LIMITED) on 25-11-26."
        val p = TransactionParser.parse(text, "alerts@hdfcbank.bank.in")!!
        assertEquals("Investments", Categorizer.categorize(p, text).category)
        assertTrue(Categorizer.categorize(p, text).confident)
    }
}
