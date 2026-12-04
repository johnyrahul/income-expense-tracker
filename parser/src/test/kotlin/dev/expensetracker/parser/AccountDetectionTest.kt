package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Account detection cases taken from real (masked) alerts that created duplicate accounts. */
class AccountDetectionTest {

    private fun parse(text: String, sender: String? = null) =
        requireNotNull(TransactionParser.parse(text, sender)) { "Expected a transaction from: $text" }

    @Test fun mutualFundSipIsInvestmentWithoutAccount() {
        val t = parse(
            "Dear Investor, Your SIP Purchase in Folio XXXX9231/82 under HDFC Small Cap Fund - Regular Growth for Rs. 4,999.75 has been processed at NAV of 120.45 on 02-12-2026.",
            "AD-HDFCMF-S",
        )
        assertEquals(499975L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertTrue(t.isInvestment)
        assertNull(t.bank)
        assertNull(t.accountLast4)
        assertEquals("Investments", Categorizer.categorize(t, "").category)
    }

    @Test fun neftMoneyTransferToPayeeIsDebit() {
        val t = parse(
            "HDFC Bank : NEFT money transfer Txn No HDFCH00123456789 for Rs INR 30,000.00 has been credited to Ramesh Kumar on 30-11-2026 at 11:15:02",
            "VM-HDFCBK",
        )
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(3000000L, t.amountPaise)
        assertNull(t.accountLast4)
        assertEquals("HDFC", t.bank)
    }

    @Test fun upiAtmWithdrawalReadsUnmaskedAccount() {
        val t = parse("UPI ATM Withdrawal:Rs.2500. From:HDFC Bank A/c 5000 At:HDFC ATM On:01-12-26", "AD-HDFCBK")
        assertEquals("5000", t.accountLast4)
        assertEquals(AccountKind.BANK, t.accountKind)
        assertEquals(TxnType.DEBIT, t.type)
    }

    @Test fun cardPaymentReceivedEndingWith() {
        val t = parse(
            "DEAR CARDMEMBER, PAYMENT OF Rs. 12,345.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 1537 ON 01-DEC-26. THANK YOU",
            "AD-HDFCBK",
        )
        assertEquals("1537", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertTrue(t.isCardBillPayment)
    }

    @Test fun refundCreditedToCardEnding() {
        val t = parse("Rs.499.00 has been credited to your HDFC Bank card ending 1537 on 01-12-26 as refund from AMAZON", "AD-HDFCBK")
        assertEquals("1537", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals(TxnType.CREDIT, t.type)
    }

    @Test fun cardSpendWithoutCreditWordIsCreditCard() {
        val t = parse("Rs.8094.4 spent on HDFC Bank Card x1537 at RELIANCE SMART on 2026-11-28:19:02:11. Not You? Call 18002586161", "AD-HDFCBK")
        assertEquals("1537", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
    }

    @Test fun debitCardSpendStaysBank() {
        val t = parse("Rs.350.00 spent on HDFC Bank Debit Card x4455 at CAFE COFFEE DAY on 2026-11-28", "AD-HDFCBK")
        assertEquals(AccountKind.BANK, t.accountKind)
    }

    @Test fun sbiUpiAppAlertHasNoBank() {
        val t = parse(
            "Dear SBI User, your A/c X5000-credited by Rs.2463 on 05Oct26 transfer from Suresh Ref No 527812345678 -SBI",
            "JM-SBIUPI-S",
        )
        assertEquals("5000", t.accountLast4)
        assertNull(t.bank)
        assertEquals(TxnType.CREDIT, t.type)
    }

    @Test fun sbiDepositToOwnAccountIsCredit() {
        val t = parse(
            "Your A/C XXXXX0398 Credited INR 12,500.00 on 10/06/26 -Deposit by transfer from Mr. Ramesh. Avl Bal INR 12,500.00-SBI",
            "AD-SBIBNK",
        )
        assertEquals("0398", t.accountLast4)
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("SBI", t.bank)
    }

    @Test fun loanApplicationIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Dear Customer, your loan application no 12345678 for Rs.5,00,000 has been received. SBI",
                "AD-SBIBNK",
            ),
        )
    }

    @Test fun epfoBalanceIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Dear Member, your contribution of Rs. 3,600 for due month 112026 has been received. Your Passbook Balance against TNMAS00123450001415 is Rs. 2,45,000. -EPFO",
                "VM-EPFOHO",
            ),
        )
    }

    @Test fun dcbBankIsRecognised() {
        val t = parse("INR 2.00 credited to your DCB Bank A/c XX3643 on 01-12-26 by UPI", "AD-DCBBNK-S")
        assertEquals("DCB Bank", t.bank)
        assertEquals("3643", t.accountLast4)
    }

    @Test fun folioNumberIsNotAnAccount() {
        val t = parse("Rs.1000 debited from A/c XX5000 for SIP folio 9231/82", "AD-HDFCBK")
        assertTrue(t.isInvestment)
    }

    @Test fun unmaskedThreeDigitsAreNotAnAccount() {
        val t = parse("Rs.150 debited from a/c 189 on 01-12-26 to VPA abc@okicici", "AD-ICICIB")
        assertNull(t.accountLast4)
    }
}
