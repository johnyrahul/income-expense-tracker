package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Broker emails that name the fund a bank's SIP debit bought (Paytm Money templates). */
class FundOrdersTest {

    @Test fun orderSentToAmcNamesTheFund() {
        val o = FundOrders.parse(
            "Order Sent to AMC. ₹ 5,000 Order Sent to AMC Hi Customer, Your below investment has been successfully placed with the AMC. " +
                "HDFC Small Cap Fund Direct- Growth SIP AMC usually takes 4-5 business days to confirm the investment.",
        )!!
        assertEquals(5_000_00L, o.amountPaise)
        assertEquals("HDFC Small Cap Fund Direct - Growth", o.fund)
    }

    @Test fun fundNamesWithDigitsAndAmpersands() {
        val index = FundOrders.parse(
            "Order Sent to AMC. ₹ 5,000 Order Sent to AMC Hi Customer, Your below investment has been successfully placed with the AMC. " +
                "ICICI Prudential Nifty Next 50 Index Direct-Growth SIP AMC usually takes 4-5 business days",
        )!!
        assertEquals("ICICI Prudential Nifty Next 50 Index Direct - Growth", index.fund)
        val mirae = FundOrders.parse(
            "Your Investments are successful. ₹10,000 Investment Successful Hi Customer, Your investment request has been successfully processed. " +
                "Please find the transaction details below: Mirae Asset Large & Midcap Fund Direct-Growth SIP Transaction ID: P-MF-MIRAS-K-031226-1",
        )!!
        assertEquals(10_000_00L, mirae.amountPaise)
        assertEquals("Mirae Asset Large & Midcap Fund Direct - Growth", mirae.fund)
    }

    @Test fun otherEmailsAreNotFundOrders() {
        assertNull(FundOrders.parse("Your Mutual Fund Masterclass is on Dec, 04. Hey Customer, Your Mutual Fund Masterclass is at 11 AM."))
        assertNull(FundOrders.parse(
            "Debit transaction alert for Axis Bank A/c. Your A/c no. XX1234 has been debited with INR 10000.00 by ACH-DR-BD-BSE Limited-TXVN.",
        ))
    }

    @Test fun tellsWhetherADebitIsAlreadyNamed() {
        assertTrue(FundOrders.namesAFund("HDFC Small Cap Fund Direct - Growth"))
        assertFalse(FundOrders.namesAFund("BD-BSE Limited"))
    }
}
