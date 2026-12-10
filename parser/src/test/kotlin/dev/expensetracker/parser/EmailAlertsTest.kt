package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bank and card alert emails, as the Gmail importer hands them to the parser ("<subject>. <body>").
 * Each case comes from a real template that was reviewed with the user; numbers are made up.
 */
class EmailAlertsTest {

    private fun parse(text: String, sender: String? = null) =
        requireNotNull(TransactionParser.parse(text, sender)) { "Expected a transaction from: $text" }

    private fun category(text: String, sender: String? = null): CategoryGuess {
        val t = parse(text, sender)
        return Categorizer.categorize(t, text)
    }

    // --- Not transactions: offers, notices, vouchers ---------------------------------------------

    @Test fun hdfcLoanOfferIsIgnored() {
        assertNull(TransactionParser.parse(
            "Credit Card xx1234: Loan Facility Reminder. Rs. 294000 loan option available ------ To view this message in HTML format, click here",
            "Emailer@hdfcbank.net",
        ))
        assertNull(TransactionParser.parse(
            "Credit Card xx1234: New Loan Benefit Available. A loan amount of Rs. 50000 is available on your card ----",
            "Emailer@hdfcbank.net",
        ))
        assertNull(TransactionParser.parse(
            "Credit Card xx1234: Loan Facility Reminder. Check eligible amount and rate details ---- HDFC Bank Dear Rahul, a loan of Rs. 294000 is waiting",
            "Emailer@hdfcbank.net",
        ))
    }

    @Test fun loanAndLimitOffersAreIgnored() {
        val sender = "information@mailers.hdfcbank.bank.in"
        listOf(
            // Read as a ₹5 lakh credit filed under Interest ("funds credited to your Bank A/C", "Interest Rate").
            "Your loan eligibility on Card xx1234. Rs. 500000 based on your repayment history ---- To view this message in HTML format, " +
                "click here ---- Unlock Your Highest Eligible Loan Amount! Dear Rahul Your HDFC Bank Credit Card just unlocked a loan - reserved " +
                "exclusively for the most loyal customers. Check, confirm & get funds credited to your Bank A/C in seconds! Loan Amount " +
                "Interest Rate Processing Fee Rs. 5,00,000 0.96% p.m Rs. 1799",
            "Credit Card xx1234: View Loan on Card Details. Rs. 500000 available at 0.96% p.m. ---- Rs. 2201 EMI Per Lakh, Per Month " +
                "View Details > Eligible Loan Amount Rs. 500000 ROI 0.96% per month Flat Processing Fee | Easy Pre-Closure | Instant Disbursal",
            "Card xx1234: Zero Processing Fee Loan Update. Rs. 500000 Loan @ Rs. 0 fee on your credit card ---- Limited Period Offer !! " +
                "Dear Customer, Avail HDFC Bank Loan on Credit Card with no extra charges, valid till 30 th Nov 2026.",
            "A/c No.xx1234 Update: 10 second loan disbursement facility now available. Get your HDFC Bank Xpress Personal Loan today! ---- " +
                "Rates dropped | Limited Period Offer Dear Rahul, we have reduced our rates on your Xpress Personal Loan of up to Rs. 2.91 Lacs.",
            "A/C No. xx1234 : Important Update on Your Loan. Get up to Rs. {{LOANAMT}} at reduced rates >> ---- Dear {{FIRST_NAME}}, " +
                "Here's an update on your HDFC Bank A/c {{ACCT_LAST4_DIGIT}}",
            "A/c xx1234: Congratulations! Loan Limit Boosted to ₹2.63 Lacs. Your Pre-approved Xpress Loan jumps from ₹2.08 Lacs → ₹2.63 Lacs",
            "Card xx1234: Higher Loan Eligibility Update. Rate starts at 0.96% p.m. ---- Check Your Offer >> Warm regards, HDFC Bank",
            "A/C No. xx1234: Pre-approved Loan Facility Details. Account Update ---- NEED FUNDS? PICK UP YOUR PHONE! Get funds in just 3 steps",
        ).forEach { assertNull(it, TransactionParser.parse(it, sender)) }
    }

    @Test fun banksMarketingMailersAreIgnored() {
        // Whatever the wording: a bank's marketing address never sends transaction alerts.
        val text = "Rahul, a ₹750 voucher for Diwali treats. Shop with EASYEMI on HDFC Bank Credit Card xx 1234"
        assertNull(TransactionParser.parse(text, "information@mailers.hdfcbank.bank.in"))
        assertNull(TransactionParser.parse("Rs. 500 credited to your account on referral", "no-reply@offers.scapia.cards"))
        // The banks' alert addresses are still read.
        assertTrue(TransactionParser.parse("Rs. 500 credited to your HDFC Bank A/c XX1234 from ACME on 01-12-26", "alerts@hdfcbank.net") != null)
    }

    @Test fun emiProcessingFeePromoIsIgnored() {
        assertNull(TransactionParser.parse(
            "Every EMI = 0 Processing Fee 🤑. 96 The processing fee is on us for all your EMIs, valid till 15th November " +
                "Every purchase you split into EMI until 15th Nov comes with zero processing fee. That's ₹399 saved, every single time.",
            "hello@scapia.cards",
        ))
    }

    @Test fun spendTargetOfferIsIgnored() {
        assertNull(TransactionParser.parse(
            "Spend and unlock bonus YES Rewardz with YES BANK Credit Card. To view this message in HTML format, click here " +
                "Earn & Celebrate With Every Spend Enjoy bonus 4000 YES Rewardz on spending minimum of INR 82000 using your " +
                "YES BANK Credit Card 1234. Hurry! Offer valid till 30 th November 2026.",
            "customer.communication@custcom.yes.bank.in",
        ))
    }

    @Test fun milestoneVoucherIsIgnored() {
        assertNull(TransactionParser.parse(
            "Download Now | Rs. 500 Milestone Gift Voucher from HDFC BANK MONEYBACK PLUS CREDIT CARD. HDFC Dear CUSTOMER, Congrats! " +
                "You have achieved ₹50,000 spends with your HDFC Bank MoneyBack Plus Credit Card . Here is your Quarterly Milestone Voucher worth ₹ 500.",
            "Emailer@hdfcbank.net",
        ))
        assertNull(TransactionParser.parse(
            "Confidential - Here is your Gift Voucher from HDFC Bank Credit Card. Dear CUSTOMER, Greetings! You've received a Flipkart Gift Card " +
                "Gift Code from HDFC Bank Credit Cards. Please find your voucher details below: QR Code Voucher Code Face Value PIN Expiry Date 250.00 21 Jun 2027",
            "Emailer@hdfcbank.net",
        ))
    }

    @Test fun cardEmiConversionIsIgnored() {
        // The purchase itself was already reported; the EMI notice would count it twice.
        assertNull(TransactionParser.parse(
            "ICICI Bank Credit Cards- EMI on Card 17-Aug-2026 to 17-Aug-2026. ICICI Bank Online Dear Customer, As per your request, " +
                "we have converted the purchase made on your Credit Card 4315XXXXXXXX1234 for Rs 21,935.00 on August 17, 2026 into Equated Monthly Instalments (EMIs).",
            "credit_cards@icicibank.com",
        ))
    }

    @Test fun loanOverdueNoticeIsIgnored() {
        assertNull(TransactionParser.parse(
            "CBSSBI ALERT. Greetings from SBI ! Dear Customer, your CC/OD A/c XXXXX777000 irregular by INR 13,577.08. " +
                "Please pay immediately to avoid penal charges. Ignore if already paid. -SBI",
            "cbssbi.cas@alerts.sbi.co.in",
        ))
        assertNull(TransactionParser.parse(
            "AGR LOAN ACCOUNT NO. XXXXX777000. Common-1 st Notice State Bank of India Branch To Shri Customer Letter No: SBI/1/2 " +
                "Dated: 17/11/2026 Madam/Dear Sir, YOUR AGR LOAN ACCOUNT NO. XXXXX777000 1. You have availed a loan. The account is overdue by Rs. 13,577.08 deposit of Rs",
            "cbssbi.cas@alerts.sbi.co.in",
        ))
    }

    @Test fun insurerPremiumReceiptIsIgnored() {
        // An insurer thanking a policy holder: the payment itself shows up as a card/bank alert.
        assertNull(TransactionParser.parse(
            "Communication on Payment received from Customer. Dear C P JOSE, Greetings from HDFC ERGO! Thank you for making the premium payment " +
                "for PRIVATE CAR COMPREHENSIVE policy. Reference No.: 1122608401581 Premium Amount: Rs. 5308",
            "customerservice@hdfcergo.com",
        ))
    }

    // --- Direction ----------------------------------------------------------------------------

    @Test fun iciciStandingInstructionIsASpend() {
        val text = "Transaction Success notification for Standing Instruction on your ICICI Bank Credit Card. ICICI Bank Online Dear Customer, " +
            "We have successfully processed your payment of INR 199.00 towards NETFLIX, with Standing Instruction Xq98a2gomo, on 18/08/2026, " +
            "through your ICICI Bank Credit Card 1234. Click here to manage your Standing Instructions."
        val t = parse(text, "credit_cards@icicibank.com")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(19900L, t.amountPaise)
        assertEquals("NETFLIX", t.merchant)
        assertEquals("1234", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("Entertainment", Categorizer.categorize(t, text).category)
    }

    // --- Merchants ----------------------------------------------------------------------------

    @Test fun hdfcCardEmailMerchantIsAfterTowards() {
        val t = parse(
            "A payment was made using your Credit Card. HDFC BANK --> Dear Customer, Greetings from HDFC Bank. We would like to inform you that " +
                "Rs. 4175.56 has been debited from your HDFC Bank Credit Card ending 1234 towards H AND F ONE STOP SERVI on 28 Nov, 2026 at 21:54:25 . " +
                "To check your available balance, outstanding amount, or view recent transactions, you may use: Mycards",
            "alerts@hdfcbank.bank.in",
        )
        assertEquals("H AND F ONE STOP SERVI", t.merchant)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("1234", t.accountLast4)
    }

    @Test fun yesBankCardUpiMerchantHasNoUpiPrefix() {
        val t = parse(
            "YES BANK - Transaction Alert. YES Bank Dear Customer, Greetings from YES BANK. INR 159.00 has been spent on your YES BANK Credit Card " +
                "ending with 1234 at UPI_GOOD SAMARITAN MED on 05-12-2026 at 07:52:33 am. Avl Bal INR 318,621.94. In case of suspicious transaction, " +
                "to block your card, SMS BLKCC {Space}{Last 4 digits of card number} to 9840909000",
            "alerts@yes.bank.in",
        )
        assertEquals("GOOD SAMARITAN MED", t.merchant)
        assertEquals(15900L, t.amountPaise)
        assertEquals("1234", t.accountLast4)
    }

    @Test fun axisAchEmailMerchantIsThePayee() {
        val text = "Debit transaction alert for Axis Bank A/c. 03-12-2026 Dear Customer, Thank you for banking with us. We wish to inform you that your " +
            "A/c no. XX1234 has been debited with INR 10000.00 on 03-12-2026 07:27:04 IST by ACH-DR-BD-BSE Limited-TXVN. To check your available " +
            "balance, please click here . Please SMS BLOCKALL <Space> <Cust ID> to +91 995186000"
        val t = parse(text, "alerts@axisbank.com")
        assertEquals("BD-BSE Limited", t.merchant)
        assertEquals("Investments", Categorizer.categorize(t, text).category)
    }

    @Test fun hdfcAchDebitEmailNamesThePayee() {
        val text = "View: Account update for your HDFC Bank A/c. HDFC BANK --> Dear Customer, Greetings from HDFC Bank! Rs. INR 13,367.00 is deducted " +
            "from your account ending XX1234 and added to ACH D- LIC OF INDIA-3172194121126 account on 28-NOV-2026. The available balance in your " +
            "account is Rs. INR 3,076.60. The balance in the account does not include uncleared cheque amount"
        val t = parse(text, "alerts@hdfcbank.bank.in")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(1336700L, t.amountPaise)
        assertEquals("LIC OF INDIA", t.merchant)
        assertEquals(PaymentMode.OTHER, t.mode)
    }

    @Test fun sbiTransferNamesThePerson() {
        val text = "CBSSBI ALERT. Greetings from SBI ! Your A/C XXXXX361234 Debited INR 2,200.00 on 10/11/26 -Transferred to Mrs. ANITA KUMAR. " +
            "Avl Balance INR 25,697.65-SBI Please do not reply to this email. For any queries, please call our toll free numbers 18001234"
        val t = parse(text, "cbssbi.cas@alerts.sbi.co.in")
        assertEquals("ANITA KUMAR", t.merchant)
        assertEquals("1234", t.accountLast4)
        val guess = Categorizer.categorize(t, text)
        assertEquals(Categorizer.TRANSFERS, guess.category)
        assertFalse(guess.confident)
    }

    // --- Card numbers -------------------------------------------------------------------------

    @Test fun iciciPaymentReceivedUsesLastDigitsOfCard() {
        val text = "Payment received on your ICICI Bank Credit Card.. Dear Customer, Oct 31,2026 Greetings from ICICI Bank! We have received payment of " +
            "INR 22,010.44 on your ICICI Bank Credit Card account 4315 XXXX XXXX 1234 on 31-Oct-2026. Looking forward to more opportunities to be of service to you."
        val t = parse(text, "credit_cards@icicibank.com")
        assertEquals("1234", t.accountLast4)
        assertTrue(t.isCardBillPayment)
        assertEquals(Categorizer.CARD_BILL, Categorizer.categorize(t, text).category)
    }

    // --- Full email bodies, with the boilerplate that used to confuse the parser -----------------

    private val dcbPreamble = "Email disclaimer, please note! 1) Please do not reply or email to the sender's email ID, the sender email ID is not " +
        "monitored. 2) For clarification please email customercare@dcb.bank.in or contact DCB Customer Care 022-68997777, 040-68157777. We will " +
        "be delighted to take your questions and feedback. 3) DCB Bank Ltd. uses this email ID to alert customers about transactions in their " +
        "DCB Bank Account. Your email ID was registered with the Bank based on the information provided by the account holder. 4) DCB Bank Ltd. " +
        "disclaims responsibility to respond to communication received in the unmonitored email ID & reserves the right to withdraw this service " +
        "without prior information. "

    @Test fun dcbDebitEmailIsADebit() {
        val t = parse(
            "DCB Bank email alert: Account debit intimation. $dcbPreamble Dear Customer, Thank you for banking with DCB Bank. Your account number " +
                "***1234 is debited by INR 100.00 on 02-12-2026 07:41:26 PM IST on account of outward fund transfer. Available Bal is INR 6433.7",
            "alerts@dcbbank.com",
        )
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(10000L, t.amountPaise)
        assertEquals("1234", t.accountLast4)
        assertEquals(643370L, t.balancePaise)
    }

    @Test fun dcbFooterAtmIsNotACashWithdrawal() {
        val text = (
            "DCB Bank email alert: Account debit intimation. $dcbPreamble Dear Customer, Thank you for banking with DCB Bank. Your account number " +
                "***1234 is debited by INR 100.00 on 02-12-2026 07:41:26 PM IST on account of outward fund transfer. Available Bal is INR 6433.7 " +
                "For clarification please contact DCB Customer Care 022-68997777 Thank you P.S. Track your DCB Account transactions with SMS alerts. " +
                "It is free! Please remember to update your mobile phone number at the nearest DCB Bank ATM or branch."
        )
        val t = parse(text, "alerts@dcb.bank.in")
        assertEquals(PaymentMode.OTHER, t.mode)
        assertNull(t.merchant)
        assertEquals(643370L, t.balancePaise)
        // No payee: still a transfer (counted as spending), for the user to review.
        assertEquals(CategoryGuess(Categorizer.TRANSFERS, false), Categorizer.categorize(t, text))
    }

    @Test fun dcbTransferEmailNamesThePayee() {
        val t = parse(
            "DCB Bank email alert: Account debit intimation. $dcbPreamble Dear Customer, Thank you for banking with DCB Bank. Your DCB Account " +
                "number ***1234 is debited with INR 120000.00 on account of fund transfer to ANITA KUMAR DT:14-08-2026 05:58:46 PM IST . Available Bal is INR 6328.36",
            "alerts@dcbbank.com",
        )
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(12000000L, t.amountPaise)
        assertEquals("ANITA KUMAR", t.merchant)
    }

    @Test fun dcbCreditEmailIsACredit() {
        val t = parse(
            "DCB Bank email alert: Account credit intimation. $dcbPreamble Dear Customer, Thank you for banking with DCB Bank. Your account number " +
                "***1234 is credited by INR 2329.00 on 17-11-2026 04:21:20 AM IST . Available Bal is INR 6533.7 For clarification please contact DCB Customer Care",
            "alerts@dcbbank.com",
        )
        assertEquals(TxnType.CREDIT, t.type)
        assertEquals(232900L, t.amountPaise)
    }

    @Test fun iciciStandingInstructionWithFooterIsASpend() {
        // The footer says "If you have erroneously received this message", which must not make it a credit.
        val t = parse(
            "Transaction Success notification for Standing Instruction on your ICICI Bank Credit Card. ICICI Bank Online Dear Customer, We have " +
                "successfully processed your payment of INR 199.00 towards NETFLIX, with Standing Instruction Xq98a2gomo, on 18/08/2026, through your " +
                "ICICI Bank Credit Card 1234. Click here to manage your Standing Instructions. Sincerely, ICICI Bank Limited. This is a system generated " +
                "e-mail. If you have erroneously received this message, please delete it immediately and notify the sender.",
            "credit_cards@icicibank.com",
        )
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("NETFLIX", t.merchant)
    }

    @Test fun loanOfferWithLinkIsIgnored() {
        assertNull(TransactionParser.parse(
            "Credit Card xx1234: Loan Facility Reminder. Rs. 500000 loan option available ------------ To view this message in HTML format, " +
                "click here: https://t13.mailers.hdfcbank.bank.in/r/?id=t4bd2f009,683fdb,58ae8f&p1=%40KV1youpzdiNLj8OFcUpzz0ItbZEMPVH6fVQxtj84xq%2BK",
            "Emailer@hdfcbank.net",
        ))
    }

    @Test fun dematBillNoticeIsIgnored() {
        // The bill is auto-debited later, and that debit has its own alert.
        assertNull(TransactionParser.parse(
            "Your Axis Securities Account & Payment Instructions for Demat Account 19201576. Axis Direct Dear Customer, Thank you for choosing " +
                "Axis Direct as your investment partner. Your Demat Account bill for August 2026 amounting to ₹ 663.75 for Demat Account No. 19201576 " +
                "has been generated. Please find the invoice attached for your reference.",
            "noreply@axisdirect.in",
        ))
    }

    @Test fun chargeNewsletterIsIgnored() {
        assertNull(TransactionParser.parse(
            "Important: Non-Maintenance Charges Charged from Your Account. Hello, If your email software can't display HTML emails. You can view " +
                "the newsletter by clicking here: https://trkp.aclemails.com/c/v/2/v1/200650/919868f206c66ab7.9978bf2a",
            "alerts@hdfcbank.net",
        ))
    }

    // --- Categories the user chose in the review (2026-12-08) ----------------------------------

    private fun yesCardSpend(merchant: String) =
        "YES BANK - Transaction Alert. INR 120.00 has been spent on your YES BANK Credit Card ending with 1234 at UPI_$merchant on 06-10-2026 at 08:30:55 pm. Avl Bal INR 315,094.93."

    private fun yesCategory(merchant: String) = category(yesCardSpend(merchant), "alerts@yes.bank.in")

    @Test fun neighbourhoodShopsAreGroceries() {
        for (m in listOf("P K P STORES", "KWALITY MARGIN FRE", "KWALITY MARGINFREE", "ELITE SUPER MARKET", "JJAYADEVAN FRUITS", "BINOJ VEGITABLES A", "DURGA VEGETABLES")) {
            val g = yesCategory(m)
            assertEquals(m, "Groceries", g.category)
            assertTrue(m, g.confident)
        }
    }

    @Test fun medicalsAndDentalAreHealth() {
        for (m in listOf("C M MEDICALS", "GOOD SAMARITAN MED", "CHERUPUSHPAM MEDIC", "HYGEA MEDICALS", "THATTIL DENTAL CAR")) {
            assertEquals(m, "Health", yesCategory(m).category)
        }
    }

    @Test fun keralaHotelIsARestaurant() {
        for (m in listOf("STAR HOTEL", "RUCHIMELAM HOTEL A", "MALABAR PRIME REST", "THE RICEBOWL RESTA")) {
            assertEquals(m, "Food & Dining", yesCategory(m).category)
        }
    }

    @Test fun licPremiumIsAnInvestment() {
        val text = "View: Account update for your HDFC Bank A/c. HDFC BANK --> Dear Customer, Greetings from HDFC Bank! Rs. INR 13,367.00 is deducted " +
            "from your account ending XX1234 and added to ACH D- LIC OF INDIA-3172194121126 account on 28-NOV-2026. The available balance in your account is Rs. INR 3,076.60."
        val g = category(text, "alerts@hdfcbank.bank.in")
        assertEquals("Investments", g.category)
        assertTrue(g.confident)
    }

    @Test fun payrollCreditIsSalary() {
        val text = "Credit transaction alert for Axis Bank A/c. 31-07-2026 Dear Customer, Thank you for banking with us. We wish to inform you that your " +
            "A/c no. XX1234 has been credited with INR 267488.00 on 31-07-2026 at 13:35:57 IST by NEFT/IDFB6212M5503432/RZPX. To check your available balance, please click here ."
        val g = category(text, "alerts@axisbank.com")
        assertEquals("Salary", g.category)
        assertTrue(g.confident)
        // A small payout through the same service may be a refund: ask.
        val small = category(text.replace("267488.00", "450.00"), "alerts@axisbank.com")
        assertEquals("Salary", small.category)
        assertFalse(small.confident)
    }

    // --- Batch 2 (2026-12-08) ------------------------------------------------------------------

    @Test fun shopCreditIsARefund() {
        val g = category(
            "New Deposit Alert: Check your A/c balance now!. HDFC BANK --> Dear Customer, You have received a credit in your HDFC Bank account. " +
                "Details of the transaction: Amount received: INR 50,503.60 Account: XX1234 Date: 21-AUG-2026 Reference Details: FLIPKART PAYMENTS GURGAON IN Available Balance: INR 72,639.28",
            "alerts@hdfcbank.bank.in",
        )
        assertEquals("Refund", g.category)
    }

    @Test fun insuranceClaimIsARefund() {
        val g = category(
            "New Deposit Alert: Check your A/c balance now!. HDFC BANK --> Dear Customer, You have received a credit in your HDFC Bank account. " +
                "Details of the transaction: Amount received: INR 5,900.00 Account: XX1234 Date: 16-OCT-2026 Reference Details: NEFT Cr-ICIC0099999-ICICI LOMBARD GENERAL INSURANCE CO LTD-A CUSTOMER",
            "alerts@hdfcbank.bank.in",
        )
        assertEquals("Refund", g.category)
    }

    @Test fun bankServiceChargesAreBills() {
        val g = category(
            "View: Account update for your HDFC Bank A/c. HDFC BANK --> Dear Customer, Greetings from HDFC Bank! Rs. INR 120.80 is deducted from your " +
                "account ending XX1234 and added to AQB SER CHGS INC GST Jun26 account on 04-OCT-2026. The available balance in your account is Rs. INR 2,106.20.",
            "alerts@hdfcbank.bank.in",
        )
        assertEquals("Bills & Utilities", g.category)
    }

    @Test fun fuelTollsAndFibre() {
        assertEquals("Fuel", yesCategory("SREEVALSAM FUELS").category)
        assertEquals("Fuel", yesCategory("PULLUR PETRO CITY").category)
        assertEquals("Transport", yesCategory("NATIONAL HIGHWAYS").category)
        assertEquals("Bills & Utilities", yesCategory("AIR FIBER PAYMENT").category)
    }

    @Test fun cardUpiToAPersonIsALocalShop() {
        val small = yesCategory("SOFIYA S")
        assertEquals(Categorizer.LOCAL_SHOP, small.category)
        assertTrue(small.confident)
        val big = category(yesCardSpend("NIMISHA E S").replace("INR 120.00", "INR 2,500.00"), "alerts@yes.bank.in")
        assertEquals(Categorizer.LOCAL_SHOP, big.category)
        assertFalse(big.confident)
    }

    // --- Footers ------------------------------------------------------------------------------------

    private val axisFooter = " ****This is a system generated communication and does not require signature. **** E001001828_07_2023 " +
        "Reach us at: Chat Web Support Mobile App Internet Banking WhatsApp Branch Locator Copyright Axis Bank Ltd. All rights reserved. " +
        "Please do not share your Internet Banking details, such as user ID/password or your Credit/Debit Card number/CVV/OTP with anyone, " +
        "either over phone or through email."

    @Test fun axisAchAlertWithSecurityFooterIsNotTakenForAnOtp() {
        val text = "Debit transaction alert for Axis Bank A/c. 01-12-2026 Dear Customer, Thank you for banking with us. We wish to inform you that your " +
            "A/c no. XX1234 has been debited with INR 10000.00 on 01-12-2026 06:57:55 IST by ACH-DR-BD-BSE Limited-TXVN. Regards, Axis Bank Ltd." + axisFooter
        val t = parse(text, "alerts@axis.bank.in")
        assertEquals(10_000_00L, t.amountPaise)
        assertEquals(AccountKind.BANK, t.accountKind)
        assertEquals(PaymentMode.OTHER, t.mode)
        assertEquals("Investments", Categorizer.categorize(t, text).category)
    }

    @Test fun axisUpiSummaryFooterDoesNotMakeItACardSpend() {
        val text = "INR 1653.00 was debited from your A/c no. XX1234.. 01-12-2026 Dear Customer, Here's the summary of your transaction: " +
            "Amount Debited: INR 1653.00 Account Number: XX1234 Date & Time: 01-12-26, 16:50:55 IST Transaction Info: UPI/P2M/917400000000/SOME MERCHANT " +
            "If this transaction was not initiated by you: To block UPI: SMS BLOCKUPI <Customer ID> to +919951860002 from your registered mobile number. " +
            "Always open to help you. Regards, Axis Bank Ltd." + axisFooter
        val t = parse(text, "alerts@axis.bank.in")
        assertEquals(1653_00L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(AccountKind.BANK, t.accountKind)
        assertEquals(PaymentMode.UPI, t.mode)
        assertEquals("1234", t.accountLast4)
    }

    // --- Bill-pay app receipts ------------------------------------------------------------------------

    @Test fun amazonPayBillReceiptIsAWalletBill() {
        val text = "Your Electricity bill payment for Rs.220.00 is successful. Hi Customer, Your bill payment of Electricity is successful. " +
            "Paid to Kerala Electricity Payment Details Amount ₹220 Convenience fee ₹0 Paid Amount ₹220.00 Order Id 403-0000000-0000000 " +
            "Subscriber Id 1100000000000 Bharat Connect Reference Number AZ0163350858500000 Order date 01 December 2026"
        val t = parse(text, "no-reply@amazonpay.in")
        assertEquals(220_00L, t.amountPaise)
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals("Kerala Electricity", t.merchant)
        assertEquals(AccountKind.WALLET, t.accountKind)
        assertEquals(TransactionParser.AMAZON_PAY, t.bank)
        assertTrue(t.isAppReceipt)
        assertEquals(CategoryGuess("Bills & Utilities", true), Categorizer.categorize(t, text))
    }

    @Test fun amazonPayFailuresAndRemindersAreIgnored() {
        assertNull(TransactionParser.parse(
            "Your Electricity bill payment for Rs.220.00 is successful. Hi Customer, We are sorry that your Electricity bill payment for Rs.220.00 has failed.",
            "no-reply@amazonpay.in",
        ))
        assertNull(TransactionParser.parse(
            "Payment Reminder. Hi Customer, Your electricity bill payment is due on 11 Dec 2026. Due for Amount Kerala State Electricity Board Ltd. ₹ 220.00",
            "no-reply@amazonpay.in",
        ))
    }

    // --- Scapia card emails ---------------------------------------------------------------------------

    @Test fun scapiaAddOnEmailIsACardSpend() {
        val text = "Your add-on made a transaction. Desktop (Light) 96 Your add-on made a transaction Priya made a transaction on their add-on " +
            "Scapia Federal Credit Card on 2026-12-03 11:03:46 Amount\u200a ₹150.00\u200a\nMerchant Nair Store You can view the complete transaction " +
            "history and rewards anytime on the Scapia app."
        val t = parse(text, "scapiacards@federalbank.co.in")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(150_00L, t.amountPaise)
        assertEquals("Nair Store", t.merchant)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("Federal", t.bank)
        // "Store" is usually a provision store (user's choice, 2026-12-08), to review.
        assertEquals(CategoryGuess("Groceries", false), Categorizer.categorize(t, text))
    }

    @Test fun scapiaLongMerchantIsNotTakenFromTheEmiPromo() {
        val text = "Your transaction was successful. Your transaction was successful! You've earned 131 rewards for your payment on " +
            "28-11-2026 at 02:11 PM using your Scapia Federal RuPay Credit Card ending in 1234. Amount ₹2,618.00 Merchant " +
            "Ponnusamy Biriyani Kalavasal Junction Road Sa02 What's more? You can convert this spend into an EMI in just 3 easy " +
            "steps! Convert to EMI Not you? Head to Support on the Scapia app."
        val t = parse(text, "scapiacards@federalbank.co.in")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(2_618_00L, t.amountPaise)
        assertEquals("Ponnusamy Biriyani Kalavasal Junction Road Sa02", t.merchant)
        assertEquals("1234", t.accountLast4)
    }

    @Test fun scapiaPaymentEmailIsACardSpend() {
        val text = "Your transaction was successful. Desktop (Light) 96 Your transaction was successful! Your payment on 07-12-2026 at 06:48 PM " +
            "using your Scapia Federal RuPay Credit Card ending in 1959 has been successfully processed. Amount ₹406.00 Merchant Swiggy " +
            "Not you? Head to Support on the Scapia app or call 18002961199."
        val t = parse(text, "scapiacards@federalbank.co.in")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(406_00L, t.amountPaise)
        assertEquals("Swiggy", t.merchant)
        assertEquals("1959", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals("Food & Dining", Categorizer.categorize(t, text).category)
    }

    @Test fun credPaymentConfirmationIsIgnored() {
        // The bank's own debit ("... to CRED Club") is the record; CRED's receipt would repeat it.
        assertNull(TransactionParser.parse(
            "your credit card bill payment was successful. Your credit card payment was successful in 5.8 seconds YES Bank •••• 1234 " +
                "payment details amount paid ₹74,790.31 payment date Dec 04, 2026 credited to card Dec 04, 2026 Payment Method: UPI",
            "protect@cred.club",
        ))
    }

    @Test fun axisUpiToAMaskedAccountHasNoPayeeFromTheFooter() {
        val text = "INR 30000.00 was debited from your A/c no. XX1234.. 06-12-2026 Dear Customer, Here's the summary of your transaction: " +
            "Amount Debited: INR 30000.00 Account Number: XX1234 Date & Time: 06-12-26, 15:01:16 IST Transaction Info: UPI/P2A/612700000000/XXX109999 " +
            "If this transaction was not initiated by you: To block UPI: SMS BLOCKUPI <Customer ID> to +919951860002 from your registered mobile number."
        val t = parse(text, "alerts@axis.bank.in")
        assertNull(t.merchant)
        assertEquals("1234", t.accountLast4)
        assertEquals(CategoryGuess(Categorizer.TRANSFERS, false), Categorizer.categorize(t, text))
    }

    @Test fun amazonPayMerchantPaymentIsAWalletSpend() {
        val text = "Your payment of ₹ 385.22 to Zomato Limited was successful. Hi Customer, Your payment to Zomato Limited is Approved. " +
            "Amount: ₹385.22 Payment date: Saturday, 05 December, 2026 21:44:42 PM IST"
        val t = parse(text, "no-reply@amazonpay.in")
        assertEquals(385_22L, t.amountPaise)
        assertEquals("Zomato Limited", t.merchant)
        assertTrue(t.isAppReceipt)
        assertEquals(AccountKind.WALLET, t.accountKind)
        assertEquals("Food & Dining", Categorizer.categorize(t, text).category)
    }

    @Test fun iciciCardUsedForATransactionIsASpend() {
        val text = "Transaction alert for your ICICI Bank Credit Card. Dear Customer, Your ICICI Bank Credit Card XX1234 has been used for a " +
            "transaction of INR 304.00 on Dec 05, 2026 at 04:28:25. Info: AMAZON PAY IN E COMMERCE. The Available Credit Limit on your card " +
            "is INR 5,58,587.51 and Total Credit Limit is INR 6,00,000.00. The above limits are a total of the limits of all the Credit Cards " +
            "issued to the primary card holder. In case you have not done this transaction, call 18002662. This is an auto-generated e-mail. " +
            "Discover a new way of paying your Credit Card bills from your bank account. 24x7 ATM Services"
        val t = parse(text, "credit_cards@icici.bank.in")
        assertEquals(TxnType.DEBIT, t.type)
        assertEquals(304_00L, t.amountPaise)
        assertEquals("AMAZON PAY IN E COMMERCE", t.merchant)
        assertEquals("1234", t.accountLast4)
        assertEquals(AccountKind.CREDIT_CARD, t.accountKind)
        assertEquals(PaymentMode.CARD, t.mode)
        assertFalse(t.isCardBillPayment)
    }

    @Test fun storedAppReceiptsAreReadAsTheirSender() {
        val amazon = "Your payment of ₹ 385.22 to Zomato Limited was successful. Hi Customer, Your payment to Zomato Limited is Approved. Thank you, Amazon Pay"
        assertEquals("no-reply@amazonpay.in", TransactionParser.knownSenderOf(amazon))
        assertTrue(TransactionParser.parse(amazon, TransactionParser.knownSenderOf(amazon))!!.isAppReceipt)
        val cred = "your credit card bill payment was successful. Your credit card payment was successful in 5.8 seconds YES Bank •••• 1234 amount paid ₹74,790.31"
        assertNull(TransactionParser.parse(cred, TransactionParser.knownSenderOf(cred)))
        assertNull(TransactionParser.knownSenderOf("Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26"))
    }

    @Test fun axisCardEmailNamesTheMerchant() {
        val text = "INR 190 spent on credit card no. XX1234. Dear Customer, Here's the summary of your Axis Bank Credit Card Transaction: " +
            "Transaction Amount: INR 190 Merchant Name: ACME FOODS Axis Bank Credit Card No. XX1234 Date & Time: 07-12-2026, 21:54:24 IST " +
            "Available Limit*: INR 1000.00 *The information above includes the available and total credit limit. Always open to help you. Regards, Axis Bank Ltd."
        val txn = TransactionParser.parse(text, "alerts@axis.bank.in")!!
        assertEquals("ACME FOODS", txn.merchant)
        assertEquals(19000L, txn.amountPaise)
    }

    @Test fun scapiaEmiOfferIsNotTheMerchant() {
        val text = "Your transaction was successful. Your payment on 08-12-2026 at 02:50 PM using your Bank Visa Credit Card ending in 1234 has been successfully processed. " +
            "Amount ₹1,298.52 Merchant Acme* Cloud Sub + Us Want to convert this spend into EMI? Do it in just 3 easy steps on the app! Convert to EMI Not you? Head to Support."
        val txn = TransactionParser.parse(text, "cards@bank.example")!!
        assertEquals("Acme* Cloud Sub + Us", txn.merchant)
        assertEquals(129852L, txn.amountPaise)
        assertEquals("Other", Categorizer.categorize(txn, text).category)
    }

    @Test fun hdfcUpiEmailNamesThePayeeInBrackets() {
        val text = "You have done a UPI txn. Check details!. HDFC BANK --> Dear Customer, Greetings from HDFC Bank! Rs.2600.00 is debited from your account ending 1234 " +
            "towards VPA *********9876@sib (ACME TRADERS) on 08-12-26. UPI transaction reference no.: 634200000001. If you did not authorize this transaction, please report it immediately. " +
            "We're here to support you in every step of the way. Warm regards, HDFC Bank"
        val txn = TransactionParser.parse(text, "alerts@hdfcbank.bank.in")!!
        assertEquals("ACME TRADERS", txn.merchant)
        assertEquals(260000L, txn.amountPaise)
    }
}
