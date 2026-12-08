package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Bond platform emails (Wint Wealth templates, anonymised, as the app reads them). */
class BondPlatformEmailsTest {

    val sipPaid = "Payment Successfull for SIP Instalment – ₹9980.92 in Test Finance ✅. Hey Test User, Your SIP instalment of ₹9980.92 " +
        "has been successfully invested in Test Finance. Here are your investment details: Bond Name: Test Finance Returns: 11% YTM " +
        "Amount Invested: ₹9980.92 Your investment continues to earn you an additional 0.25% on all SIP investments"

    val completed = "Investment Successful for Test Finance. Hey Test User, Congratulations! Your Investment in Test Finance has been " +
        "completed. The settlement process has been completed, and securities have been credited to your Wint Wealth Demat Account. " +
        "Order ID 1234567 PRODUCT NAME Test Finance ISIN INE000X00000 SECURITY NAME TEST FINANCE LIMITED 10.5 NCD COUPON RATE 10.5% " +
        "FACE VALUE PER UNIT ₹10000 NUMBER OF UNITS 1 CLEAN PRICE PER UNIT ₹10001.06 ACCRUED INTEREST PER UNIT ₹-20.137 " +
        "TOTAL PRINCIPAL AMOUNT ₹10000 TOTAL ACCRUED INTEREST/EX INTEREST ₹-20.14 TOTAL CONSIDERATION ₹9980.92 " +
        "STAMP DUTY (TO BE PAID BY BUYER) ₹0 TOTAL INVESTMENT AMOUNT (INCLUSIVE OF STAMP DUTY) ₹ 9980.92 BUYER SETTLEMENT DETAILS"

    val interest = "💸 Just Credited: Monthly Interest for Test Capital (Test Finserve). Hey Test User, The Monthly Interest for your " +
        "investment in Test Capital (Test Finserve) has been credited to your Demat-linked bank account. 👉🏻 Total amount credited: ₹825.6 " +
        "Here are all the details for your reference: Interest amount (Pre-TDS) ₹917.3 TDS deducted ₹91.7 ISIN INE000X00001 Date of payout 26-Oct-2026"

    val amortised = "💸 Just Credited: Amortised Principal and Interest for Test Pool. Hey Test User, Amortised Principal and Monthly Interest " +
        "for your investment in Test Pool has been credited to your Demat-linked bank account. 👉🏻 Total amount credited: ₹5815.7 " +
        "Here are all the details for your reference: Principal amount credited ₹5541.2 Interest amount (Pre-TDS) ₹305 TDS deducted ₹30.5 " +
        "ISIN INE000X00002 Interest amount credited ₹274.5 Date of payout 20-Nov-2026"

    @Test fun sipPaymentIsAPurchase() {
        val p = BondPlatformEmails.parsePurchase(sipPaid)!!
        assertEquals(9_980_92L, p.amountPaise)
        assertEquals("Test Finance", p.product)
    }

    @Test fun completedOrderIsAPurchase() {
        val p = BondPlatformEmails.parsePurchase(completed)!!
        assertEquals(9_980_92L, p.amountPaise)
        assertEquals("Test Finance", p.product)
        assertEquals("1234567", p.orderId)
    }

    @Test fun monthlyInterestIsAllInterest() {
        val p = BondPlatformEmails.parsePayout(interest)!!
        assertEquals(825_60L, p.interestPaise)
        assertEquals(0L, p.principalPaise)
        assertEquals("Test Capital (Test Finserve)", p.product)
    }

    @Test fun amortisedPayoutSplitsPrincipalAndInterest() {
        val p = BondPlatformEmails.parsePayout(amortised)!!
        assertEquals(274_50L, p.interestPaise)
        assertEquals(5_541_20L, p.principalPaise)
        assertEquals("Test Pool", p.product)
    }

    @Test fun otherEmailsAreNeither() {
        val reminder = "Reminder: Upcoming SIP Instalment – ₹9980.92 on 05 Dec. Your SIP instalment of ₹9980.92 for Test Finance is due on 05 Dec."
        assertNull(BondPlatformEmails.parsePurchase(reminder))
        assertNull(BondPlatformEmails.parsePayout(reminder))
        assertNull(BondPlatformEmails.parsePurchase(interest))
        assertNull(BondPlatformEmails.parsePayout(sipPaid))
        assertNull(BondPlatformEmails.parsePurchase("Rs.500.00 debited from A/c XX1234 to VPA shop@upi on 03-12-26"))
    }
}
