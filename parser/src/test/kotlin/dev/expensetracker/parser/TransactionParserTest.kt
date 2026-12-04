package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransactionParserTest {

    private fun parse(text: String, sender: String? = null) =
        requireNotNull(TransactionParser.parse(text, sender)) { "Expected a transaction from: $text" }

    @Test fun hdfcUpiDebit() {
        val t = parse(
            "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345678 Not You? Call 18002586161/SMS BLOCK UPI to 7308080808",
            "VM-HDFCBK",
        )
        assertEquals(25000L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("SWIGGY", t.merchant)
        assertEquals("1234", t.accountLast4)
        assertEquals("HDFC", t.bank)
        assertEquals(AccountKind.BANK, t.accountKind)
        assertEquals("433812345678", t.reference)
    }

    @Test fun hdfcCreditCardSpend() {
        val t = parse(
            "Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON PAY INDIA on 2026-12-02:18:22:10. Avl Lmt: Rs.85,000.00. Not you? Call 18002586161",
            "AD-HDFCBK",
        )
        assertEquals(149900L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("AMAZON PAY INDIA", t.merchant)
        assertEquals("9876", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals(PaymentMode.CARD, t.mode)
    }

    @Test fun iciciUpiDebitWithMerchantCredited() {
        val t = parse(
            "ICICI Bank Acct XX567 debited for Rs 120.00 on 01-Dec-26; ZEPTO MARKETPLACE credited. UPI:433512345678. Call 18002662 for dispute. SMS BLOCK 567 to 9215676766.",
            "JM-ICICIT",
        )
        assertEquals(12000L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("ZEPTO MARKETPLACE", t.merchant)
        assertEquals("567", t.accountLast4)
        assertEquals("ICICI", t.bank)
        assertEquals(PaymentMode.UPI, t.mode)
    }

    @Test fun sbiUpiDebitWithoutCurrencySymbol() {
        val t = parse(
            "Dear UPI user A/C X4321 debited by 75.0 on date 02Dec26 trf to RAMESH KUMAR Refno 433698765432. If not u? call 1800111109. -SBI",
            "VK-SBIUPI-S",
        )
        assertEquals(7500L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("RAMESH KUMAR", t.merchant)
        assertEquals("4321", t.accountLast4)
        // SBI's UPI app also reports other banks' accounts, so the bank comes from the account number.
        assertEquals(null, t.bank)
    }

    @Test fun salaryCreditNeft() {
        val t = parse(
            "Dear Customer, Your A/c XX1234 is credited with INR 85,000.00 on 01-12-2026 by NEFT from ACME TECHNOLOGIES PVT LTD. Avl Bal INR 1,20,345.50",
            "AX-HDFCBK",
        )
        assertEquals(8500000L, t.amountPaise)
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("ACME TECHNOLOGIES PVT LTD", t.merchant)
        assertEquals(12034550L, t.balancePaise)
        assertEquals(PaymentMode.NEFT, t.mode)
    }

    @Test fun axisDebitUpiPath() {
        val t = parse(
            "INR 560.00 debited A/c no. XX8899 02-12-26 14:05:11 UPI/P2M/433512340000/BLINKIT Not you? SMS BLOCKUPI Cust ID to 919951860002 Axis Bank",
            "AD-AXISBK",
        )
        assertEquals(56000L, t.amountPaise)
        assertEquals("BLINKIT", t.merchant)
        assertEquals("8899", t.accountLast4)
        assertEquals("Axis", t.bank)
    }

    @Test fun atmWithdrawal() {
        val t = parse("Rs.2000 withdrawn at ATM S1AN000123 from A/c XX1234 on 01-Dec-26. Avl Bal Rs.5000.00 -Kotak", "VM-KOTAKB")
        assertEquals(200000L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(PaymentMode.ATM, t.mode)
        assertEquals("Cash Withdrawal", Categorizer.categorize(t, "").category)
    }

    @Test fun upiCreditFromPerson() {
        val t = parse("Rs 500.00 credited to your A/c XX1234 by UPI from priya@okaxis on 03-12-26. Ref 433512349999 -Kotak Bank")
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals(50000L, t.amountPaise)
        assertEquals("priya@okaxis", t.merchant)
    }

    @Test fun creditCardBillPaidFromBank() {
        val text = "Rs.15,000.00 debited from A/c XX1234 on 05-12-26 towards Credit Card payment for card ending 9876. Ref 123456789"
        val t = parse(text)
        assertTrue(t.isCardBillPayment)
        assertEquals(AccountKind.BANK, t.accountKind)
        assertEquals(Categorizer.CARD_BILL, Categorizer.categorize(t, text).category)
    }

    @Test fun creditCardPaymentReceived() {
        val t = parse("Payment of Rs 15,000.00 received towards your HDFC Bank Credit Card ending 9876 on 05-12-2026. Thank you.")
        assertTrue(t.isCardBillPayment)
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
    }

    @Test fun refundIsCredit() {
        val t = parse("Refund of Rs.499.00 from FLIPKART has been credited to your ICICI Bank Credit Card XX1111 on 02-Dec-26.")
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("Refund", Categorizer.categorize(t, "Refund of Rs.499.00 from FLIPKART").category)
    }

    @Test fun balanceIsNotTakenAsAmount() {
        val t = parse("Avl Bal Rs.10,000.00. Rs.300 debited from A/c XX1234 to VPA uber@hdfc on 01-12-26")
        assertEquals(30000L, t.amountPaise)
    }

    @Test fun ignoresNonTransactions() {
        val junk = listOf(
            "123456 is your OTP for txn of Rs.500.00 at AMAZON on HDFC Bank card xx1234. Valid for 10 mins.",
            "Your Credit Card bill of Rs 12,345 is due on 15-12-2026. Minimum amount due Rs 620.",
            "Rs.500 will be debited from your account on 10-Dec for your SIP. Ensure sufficient balance.",
            "RAMESH has requested money from you Rs 200 on Google Pay. Pay now.",
            "Congrats! You are eligible for a pre-approved loan of Rs 5,00,000. Apply now.",
            "Get up to Rs 500 cashback on your next recharge!",
            "Your transaction of Rs 300 at SWIGGY has failed. Any amount debited will be refunded.",
            "Hi, how are you doing?",
        )
        for (msg in junk) assertNull("Should ignore: $msg", TransactionParser.parse(msg))
    }

    @Test fun senderHeuristic() {
        assertTrue(TransactionParser.isLikelyBankSender("VM-HDFCBK"))
        assertTrue(TransactionParser.isLikelyBankSender("JD-SBIUPI-S"))
        assertFalse(TransactionParser.isLikelyBankSender("+919876543210"))
        assertFalse(TransactionParser.isLikelyBankSender("9876543210"))
        assertFalse(TransactionParser.isLikelyBankSender(null))
    }
}
