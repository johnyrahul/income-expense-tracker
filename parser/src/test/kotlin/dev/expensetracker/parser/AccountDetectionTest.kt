package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Account detection cases taken from real (masked) alerts that created duplicate accounts. */
class AccountDetectionTest {

    private fun parse(text: String, sender: String? = null) =
        requireNotNull(TransactionParser.parse(text, sender)) { "Expected a transaction from: $text" }

    @Test fun fundHouseSipConfirmationIsIgnored() {
        // The bank's own debit alert already records the SIP.
        assertNull(
            TransactionParser.parse(
                "Dear Investor, Your SIP Purchase in Folio XXXX9231/82 under HDFC Small Cap Fund - Regular Growth for Rs. 4,999.75 has been processed at NAV of 120.45 on 02-12-2026.",
                "AD-HDFCMF-S",
            ),
        )
    }

    @Test fun fastagTollIsWalletSpend() {
        val t = parse("Toll of Rs.65.00 deducted from your IDFC FIRST Bank FASTag for vehicle KA01AB1234 at ATTIBELE plaza on 01-12-2026. Bal Rs.435.00", "AX-IDFCFB-S")
        assertEquals(AccountKind.WALLET, t.accountKind)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Transport", Categorizer.categorize(t, "Toll of Rs.65.00 deducted from your IDFC FIRST Bank FASTag").category)
    }

    @Test fun fastagRechargeIsSelfTransfer() {
        val text = "Your IDFC FIRST Bank FASTag has been recharged with Rs.500.00 on 01-12-2026. Bal Rs.935.00"
        val t = parse(text, "AX-IDFCFB-S")
        assertEquals(AccountKind.WALLET, t.accountKind)
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals(Categorizer.SELF_TRANSFER, Categorizer.categorize(t, text).category)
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

    @Test fun debitCardAlertIsRecognised() {
        val atm = "Dear Card Holder, Thank you for using your HDFC Bank Debit Card ending 4455 for ATM withdrawal for Rs 2000.00 in THRISSUR on 07-10-2026 18:16:46."
        assertTrue(TransactionParser.namesDebitCard(atm, "4455"))
        assertTrue(TransactionParser.namesDebitCard("Rs.350.00 spent on HDFC Bank Debit Card x4455 at CAFE", "4455"))
        assertFalse(TransactionParser.namesDebitCard(atm, "1234"))
        assertFalse(TransactionParser.namesDebitCard("Rs.350.00 spent on HDFC Bank Credit Card x4455 at CAFE", "4455"))
        assertFalse(TransactionParser.namesDebitCard("Sent Rs.400.00 From HDFC Bank A/C *4455 To RAMESH", "4455"))
        assertFalse(TransactionParser.namesDebitCard(atm, ""))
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

    @Test fun federalSpendTakesNumberFromSmsBlockCode() {
        val t = parse(
            "Rs 600.76 spent@ DISTRICT M on 06NOV26 20:09 Bal Rs 2553.24 Ref 123456789012. Not you? Call 18004251199/ SMS NO 2662 to 9895088888 -Federal Bank",
            "AX-FEDBNK-S",
        )
        assertEquals("2662", t.accountLast4)
        assertEquals("Federal", t.bank)
        assertEquals(60076L, t.amountPaise)
    }

    @Test fun yesBankCardPaymentEnding() {
        val t = parse(
            "Dear Cardmember, payment of Rs.74,790.31 is received towards your YES BANK Credit Card ending 1662. It will reflect in your Credit Card within 1-2 working days",
            "VA-YESBNK-S",
        )
        assertEquals("1662", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertTrue(t.isCardBillPayment)
    }

    @Test fun yesBankAutopayFromYesbakSender() {
        val t = parse(
            "Your RuPay Credit Card has been successfully debited with Rs.89.00 on 15/11/2026 towards Google UPI AutoPay, ab12cd@pingpay.-Yes Bank",
            "JX-YESBAK-S",
        )
        assertEquals("Yes Bank", t.bank)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
    }

    @Test fun payerVpaDoesNotDecideBank() {
        val t = parse(
            "INR 2.00 credited to your DCB Bank a/c 3643 from UPI ID goog-payments@axisbank. UPI ref. 123456789012. Available balance INR 2002.36.",
            "AD-DCBANK-T",
        )
        assertEquals("DCB Bank", t.bank)
        assertEquals("3643", t.accountLast4)
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals("DCB Bank", Banks.detect(null, "INR 2.00 credited to your DCB Bank a/c 3643 from UPI ID goog-payments@axisbank."))
    }

    @Test fun dcbAlertAccountNo() {
        val t = parse(
            "DCB Bank Alert - A/c no. *3643 is credited by INR 2329. Avail Bal is INR 6533.70 on 17-nov-2026 04:21 AM. View on Mobile Banking at https://a.dcbbk.in/abc",
            "JD-DCBANK-S",
        )
        assertEquals("DCB Bank", t.bank)
        assertEquals("3643", t.accountLast4)
        assertEquals(232900L, t.amountPaise)
    }

    @Test fun iciciThreeDigitMaskKept() {
        val t = parse(
            "ICICI Bank Acct XX189 debited for Rs 10.00 on 21-Oct-26; SHOP credited. UPI:123456789012. Call 18002662 for dispute. SMS BLOCK 189 to 9215676766.",
            "AD-ICICIT-S",
        )
        assertEquals("189", t.accountLast4)
    }

    @Test fun scapiaAddOnSpendIsCreditCard() {
        val t = parse(
            "₹150.00 spent by Priya at CAFE using their add-on Scapia Federal Credit Card. View more details on the Scapia app - Federal Bank",
            "VM-FEDSCP-S",
        )
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("Federal", t.bank)
    }

    @Test fun rewardsNoticeIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Your txn of ₹2,618.00 at SHOP on your Scapia Federal RuPay credit card earned you 5% rewards! Not you? Call 18001234567. - Federal Bank",
                "TX-FEDSCP-S",
            ),
        )
    }

    @Test fun axisNachSipIsInvestment() {
        val text = "Debit INR 5000.00 A/c no. XX1648 05-11-26 08:12:44 NACH-DR- ICICIPRUDENTIALMF NACH Not you? SMS BLOCKALL 1648 to 919951860002 - Axis Bank"
        val t = parse(text, "AX-AXISBK-S")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("1648", t.accountLast4)
        assertEquals("Axis", t.bank)
        val c = Categorizer.categorize(t, text)
        assertEquals("Investments", c.category)
        assertTrue(c.confident)
    }

    @Test fun otherNachDebitGoesToReview() {
        val text = "Debit INR 12000.00 A/c no. XX1648 05-11-26 08:12:44 NACH-DR- BAJAJ FINANCE LTD - Axis Bank"
        val t = parse(text, "AX-AXISBK-S")
        assertEquals(false, Categorizer.categorize(t, text).confident)
    }

    @Test fun axisAchDebitToBseIsInvestment() {
        val text = "Debit INR 5000.00\nAxis Bank A/c XX1648\n04-12-26 07:23:46\nACH-DR-BD-BSE Limited-TXVN\nWhatsApp BAL to 9225792257\nNot You? SMS BLOCKALL CustID to 919951860002"
        val t = parse(text, "AX-AXISBK-S")
        assertEquals(500000L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("1648", t.accountLast4)
        assertEquals("Axis", t.bank)
        assertEquals("BD-BSE Limited", t.merchant)
        assertEquals("Investments", Categorizer.categorize(t, text).category)
    }

    @Test fun axisNachProcessedNoteIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "NACH debit towards BD-BSE Limited for INR 10,000.00 with UMRN UTIB7012345678901234 has been successfully processed in A/c no. XX1648 today - Axis Bank",
                "AX-AXISBK-S",
            ),
        )
    }

    @Test fun mandateSetupAndDishonourAreIgnored() {
        assertNull(TransactionParser.parse("UPI mandate set up for Google for INR 89.00 on your A/c XX1648. - Axis Bank", "AX-AXISBK-S"))
        assertNull(TransactionParser.parse("Interest / Redemption Credit - Purple Finance Limited NCD. Interest Intimation – Purple Finance Limited 12-11-2026 Dear Debenture holder, Sub: Payment of Interest / Redemption Amount on Non-Convertible Debentures. We wish to inform you that the interest / redemption, on Non-Convertible Debentures has been credited to your bank account through NEFT. Net Interest / Redemption Amount (₹) 1,186 Bank Name State Bank of India Bank Account No. XXXXXXXXXXXX4555", "investor@registrar.in"))
        // A registrar's notice without the usual words: matched on "debenture holder" alone.
        assertNull(TransactionParser.parse("Dear Debenture Holder, interest of Rs. 500.00 on your NCDs has been credited to your account XX1234 on 01/11/2026.", "ncd@issuer.in"))
        // A debenture issuer's notice of interest sent to the bank; the bank's own alert is the record.
        assertNull(TransactionParser.parse("Muthoot Mcred Limited - Intimation of Electronic credit. Dear Debenture holder, Subject: Intimation of Electronic credit We are pleased to inform you that Interest in respect of debentures has been forwarded to your bank for crediting your account through NACH. 5. Bank Name State Bank of India 6. Account No. XXXXXXXXXXXX4555 12. Gross Interest Rs.79.00 13. Tax# Rs.0.00 14. Net Interest Rs.79.00 15. Date of Credit 09/11/2026", "ncd@muthoottu.com"))
        assertNull(TransactionParser.parse("Your NACH premium of Rs.13367.00 for policy 123456789 is dishonoured by your Bank. -LIC", "JD-LICIND-S"))
    }

    @Test fun upiToCredIsCardBill() {
        val text = "Sent Rs.25,000.00 From HDFC Bank A/C *8532 To CRED Club On 01/12/26 Ref 433812345678 Not You? Call 18002586161"
        val t = parse(text, "AD-HDFCBK")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(Categorizer.CARD_BILL, Categorizer.categorize(t, text).category)
    }

    @Test fun credAppSmsIsIgnored() {
        assertNull(TransactionParser.parse("payment of Rs.25,000 towards your HDFC Bank credit card ending 1537 is successful. - CRED", "VM-CREDIN-S"))
    }

    @Test fun creditedIsNotCred() {
        val text = "Rs.500 credited to your A/c XX8532 by UPI from SURESH. -HDFC Bank"
        val t = parse(text, "AD-HDFCBK")
        assertEquals(TxnType.CREDIT, t.type)
    }

    @Test fun cardBillPaymentsAreNotSpendOrIncome() {
        val cases = listOf(
            "INR 34200.00 debited\nA/c no. XX1648\n04-12-26, 08:26:12\nUPI/P2M/433812345678/CRED Club\nNot you? SMS BLOCKUPI Cust ID to 919951860002\nAxis Bank" to "AD-AXISBK-S",
            "Sent Rs.15148.06 From HDFC Bank A/C *5000 To CRED Club On 17/11/26 Ref 433812345678 Not You? Call 18002586161" to "BP-HDFCBN-S",
            "Sent Rs.15088.42 From HDFC Bank A/C *5000 To Scapia On 25/11/26 Ref 433812345678 Not You? Call 18002586161" to "JX-HDFCBK-S",
            "DEAR HDFCBANK CARDMEMBER, PAYMENT OF Rs. 34200.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 1537 ON 4-12-2026.YOUR AVAILABLE LIMIT IS RS. 60980.42" to "AD-HDFCBK-S",
            "Payment of INR 15148.06 has been received towards your Axis Bank Credit Card XX1378 on 17-11-26 - Axis Bank" to "JD-AXISBK-S",
            "Yay! We've received your payment of ₹15,088.42 towards your Scapia Federal credit card. -Federal Bank" to "VM-FEDSCP-S",
        )
        for ((text, sender) in cases) {
            val t = parse(text, sender)
            val c = Categorizer.categorize(t, text)
            assertTrue("$text -> ${c.category}", c.category in Categorizer.NON_SPEND_CATEGORIES)
        }
    }

    @Test fun cardStatementIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "YES BANK Credit Card XX1662 NOV-26 statement: Total due INR 74790.31 Min due INR 3512.22 Due by 10-DEC-2026",
                "VM-YESBNK-S",
            ),
        )
    }

    @Test fun epfoPassbookIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Dear XXXXXXXX1415, your passbook balance against KRXXXXXXXXXXXXXX1234 is Rs. 1,10,152/-. Contribution of Rs. 2,350/- for due month Nov-26 has been received.",
                "VA-EPFOHO-G",
            ),
        )
    }

    @Test fun merchantWalletCashbackIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Rs. 8.12 added to Zomato Money (on mobile ending with **0847). Use it on your next order. -Zomato",
                "JD-ZOMATO-S",
            ),
        )
    }

    @Test fun fundConfirmationWithMaskedFolioIsIgnored() {
        assertNull(
            TransactionParser.parse(
                "Your SIP of 03/12/2026 for Rs.9999.50 under Folio XXXXXXX7906 in Mirae Asset Large and Midcap Fund-Direct Plan-Growth has been processed.",
                "VM-MIRAEA-S",
            ),
        )
    }

    @Test fun tollWithoutFastagWordIsWalletPerTag() {
        val text = "INR 90 toll paid from IDFC FIRST Bank Tag 3XXX3320 for vehicle no. KL08BG3688 at Paliyekkara Toll plaza on 02-12-2026 10:11. Avl Bal INR 410."
        val t = parse(text, "AX-IDFCFB-S")
        assertEquals(AccountKind.WALLET, t.accountKind)
        assertEquals("3320", t.accountLast4)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Transport", Categorizer.categorize(t, text).category)
    }

    @Test fun rupayCardOnUpiIsCardSpendWithMerchant() {
        val text = "INR 192.00 spent on YES BANK Card X1662 @UPI_C M MEDICALS 27-07-2026 05:23:50 pm. Avl Lmt INR 50,000.00"
        val t = parse(text, "VM-YESBNK-S")
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("C M MEDICALS", t.merchant)
        assertTrue(Categorizer.categorize(t, text).category != Categorizer.TRANSFERS)
    }

    @Test fun upiToPersonGoesToReviewWithFullName() {
        val text = "INR 2251.00 debited\nA/c no. XX1648\n02-12-26, 17:25:39\nUPI/P2A/328916213366/NISHA.V.K\nNot you? SMS BLOCKUPI Cust ID to 919951860002\nAxis Bank"
        val t = parse(text, "AD-AXISBK-S")
        assertEquals("NISHA.V.K", t.merchant)
        assertTrue(!Categorizer.categorize(t, text).confident)
    }

    @Test fun axisAchDebitsSecondsApartAllParse() {
        for ((amt, time) in listOf("10000.00" to "06:57:58", "5000.00" to "06:57:50", "10000.00" to "06:57:55")) {
            val text = "Debit INR $amt\nAxis Bank A/c XX1648\n01-12-26 $time\nACH-DR-BD-BSE Limited-TXVN\nWhatsApp BAL to 7036165000\nNot You? SMS BLOCKALL CustID to 919951860002"
            val t = parse(text, "AX-AXISBK-S")
            assertEquals("Investments", Categorizer.categorize(t, text).category)
        }
    }

    @Test fun creditCardUpiSpendIsNeverATransfer() {
        val text = "INR 500.00 spent on YES BANK Card X1662 @UPI_RAMESH KUMAR 27-07-2026 05:23:50 pm. Avl Lmt INR 50,000.00"
        val c = Categorizer.categorize(parse(text, "VM-YESBNK-S"), text)
        assertTrue(c.category != Categorizer.TRANSFERS && c.category != Categorizer.SELF_TRANSFER)
        // The user said (2026-12-08) these are small shops' QR codes: a Local Shop expense, no review for small amounts.
        assertEquals(Categorizer.LOCAL_SHOP, c.category)
        assertTrue(c.confident)
    }
}
