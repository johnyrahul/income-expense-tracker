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
        val g = Categorizer.categorize(txn("MOTOROLA MOBILES", mode = PaymentMode.CARD), "")
        assertEquals(Categorizer.OTHER, g.category)
    }

    @Test fun aStoreIsGroceriesToReview() {
        // Usually a provision store (user's choice, 2026-12-08); a brand's store isn't, so it's asked.
        assertEquals(CategoryGuess("Groceries", false), Categorizer.categorize(txn("MOTOROLA STORE", mode = PaymentMode.CARD), ""))
        assertEquals(CategoryGuess("Groceries", false), Categorizer.categorize(txn("Nair Store", mode = PaymentMode.CARD), ""))
    }

    @Test fun salaryCredit() {
        val g = Categorizer.categorize(txn("ACME", TxnType.CREDIT, PaymentMode.NEFT), "credited SALARY FOR NOV")
        assertEquals("Salary", g.category)
    }

    @Test fun merchantKey() {
        assertEquals("amazon pay india", Categorizer.merchantKey("AMAZON  PAY-INDIA"))
    }

    @Test fun lendingIsNeitherSpendingNorIncome() {
        assertTrue(Categorizer.LENDING in Categorizer.NON_SPEND_CATEGORIES)
        assertTrue(Categorizer.LENDING in Categorizer.EXPENSE_CATEGORIES)
        assertTrue(Categorizer.LENDING in Categorizer.INCOME_CATEGORIES)
    }

    @Test fun aCardPaymentToAPersonsNameIsALocalShop() {
        // A RuPay card alert that names the payee but not UPI.
        val text = "Your transaction was successful. Your payment on 06-12-2026 at 12:37 PM using your Bank RuPay Credit Card ending in 1234 has been successfully processed. Amount ₹200.00 Merchant Ravi K S Not you?"
        val txn = TransactionParser.parse(text, "cards@bank.example")!!
        assertEquals(PaymentMode.CARD, txn.mode)
        val guess = Categorizer.categorize(txn, text)
        assertEquals(Categorizer.LOCAL_SHOP, guess.category)
        // Without UPI in the alert it could be a cut-short business name: asked once.
        assertFalse(guess.confident)
    }

    @Test fun aCardSpendThroughCredIsAPayment() {
        val text = "INR 190 spent on credit card no. XX1234. Here's the summary of your Axis Bank Credit Card Transaction: " +
            "Transaction Amount: INR 190 Merchant Name: DREAMPLUG T Axis Bank Credit Card No. XX1234 Date & Time: 07-12-2026, 21:54:24 IST"
        val txn = TransactionParser.parse(text, "alerts@axis.bank.in")!!
        val guess = Categorizer.categorize(txn, text)
        assertEquals(Categorizer.PAYMENTS, guess.category)
        assertTrue(guess.confident)
    }

    @Test fun softwareSubscriptionsAreBills() {
        val text = "Your payment on 08-12-2026 at 02:50 PM using your Bank Visa Credit Card ending in 1234 has been successfully processed. Amount ₹1,000.00 Merchant Anthropic* Claude Sub Not you?"
        val txn = TransactionParser.parse(text, "cards@bank.example")!!
        assertEquals("Bills & Utilities", Categorizer.categorize(txn, text).category)
    }

    @Test fun dividendCreditIsADividend() {
        val text = "Rs.1200.00 credited to your A/c XX1234 on 08-12-26 by ACH-CR-ACME LTD FINAL DIVIDEND"
        val txn = TransactionParser.parse(text, "alerts@hdfcbank.bank.in")!!
        assertEquals(MonthOverview.DIVIDEND, Categorizer.categorize(txn, text).category)
    }
}
