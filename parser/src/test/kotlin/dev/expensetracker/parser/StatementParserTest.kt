package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StatementParserTest {
    private val dec10 = LocalDate.of(2026, 12, 10)

    @Test fun hdfcStyleStatement() {
        val s = StatementParser.parse(
            "Your HDFC Bank Credit Card Statement for card ending 1234. Dear Customer, your statement dated 08-12-2026 " +
                "is attached. Total Amount Due: Rs. 23,456.78 Minimum Amount Due: Rs. 1,180.00 Payment Due Date: 28-12-2026",
            "Emailstatements.cards@hdfcbank.net", dec10,
        )!!
        assertEquals("HDFC", s.bank)
        assertEquals("1234", s.cardLast4)
        assertEquals(2_345_678L, s.totalDuePaise)
        assertEquals(LocalDate.of(2026, 12, 28), s.dueDate)
        assertEquals(LocalDate.of(2026, 12, 8), s.statementDate)
    }

    @Test fun monthNameDatesWithoutYearRollOver() {
        val s = StatementParser.parse(
            "ICICI Bank Credit Card XX5678 Statement. Your statement is ready. Total amount due: INR 4,500.00. Due date: January 2",
            "credit_cards@icicibank.com", LocalDate.of(2026, 12, 20),
        )!!
        assertEquals("5678", s.cardLast4)
        assertEquals(450_000L, s.totalDuePaise)
        assertEquals(LocalDate.of(2027, 1, 2), s.dueDate)
    }

    @Test fun scapiaBillWithoutCardNumber() {
        val s = StatementParser.parse(
            "Your Scapia card bill is generated. Total due ₹ 3,210.50 Pay by 15 Jan 2027 to avoid late fees.",
            "no-reply@scapia.cards", dec10,
        )!!
        assertEquals("Federal", s.bank)
        assertNull(s.cardLast4)
        assertEquals(321_050L, s.totalDuePaise)
        assertEquals(LocalDate.of(2027, 1, 15), s.dueDate)
    }

    @Test fun statementWithAmountOnlyInThePdf() {
        val s = StatementParser.parse(
            "Axis Bank Credit Card Statement for card no. XX9012. Please find attached your e-statement. The PDF is password protected.",
            "cc.statements@axisbank.com", dec10,
        )
        assertNotNull(s)
        assertNull(s!!.totalDuePaise)
        assertEquals("9012", s.cardLast4)
    }

    @Test fun notCardStatements() {
        assertNull(StatementParser.parse("Your savings account statement for November is ready.", "alerts@sbi.co.in", dec10))
        assertNull(StatementParser.parse("Consolidated Account Statement for your mutual fund folios", "camsonline.com", dec10))
        assertNull(
            StatementParser.parse(
                "Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON on 2026-12-02. Avl Lmt: Rs.85,000.00",
                "alerts@hdfcbank.net", dec10,
            ),
        )
        assertNull(
            StatementParser.parse(
                "Payment received on your credit card. We have received payment of Rs. 12,000 towards your card XX1234. " +
                    "It will reflect in your next statement.",
                "alerts@icicibank.com", dec10,
            ),
        )
    }

    @Test fun creditBalanceIsNegative() {
        val s = StatementParser.parse(
            "Your Yes Bank Credit Card statement. Card ending 1662. Total Amount Due: Rs. -120.00 Payment Due Date 05/01/2027",
            "estatement@yesbank.in", dec10,
        )!!
        assertEquals(-12_000L, s.totalDuePaise)
        assertEquals(LocalDate.of(2027, 1, 5), s.dueDate)
    }

    @Test fun billStatus() {
        val due = LocalDate.of(2026, 12, 28)
        assertEquals(BillStatus.PAID, CardBills.status(10_000_00, 10_000_00, due, dec10, false))
        assertEquals(BillStatus.PAID, CardBills.status(10_000_00, 9_999_50, due, dec10, false))
        assertEquals(BillStatus.PARTLY_PAID, CardBills.status(10_000_00, 4_000_00, due, dec10, false))
        assertEquals(BillStatus.UNPAID, CardBills.status(10_000_00, 0, due, dec10, false))
        assertEquals(BillStatus.OVERDUE, CardBills.status(10_000_00, 0, due, due.plusDays(1), false))
        assertEquals(BillStatus.PAID, CardBills.status(10_000_00, 0, due, due.plusDays(1), true))
        assertEquals(BillStatus.NOTHING_DUE, CardBills.status(-120_00, 0, due, dec10, false))
        assertEquals(BillStatus.AMOUNT_UNKNOWN, CardBills.status(null, 0, due, dec10, false))
    }
}

class BillMatcherTest {
    private fun d(day: Int, month: Int = 12) = LocalDate.of(2026, month, day)

    @Test fun cardCreditsGoToTheStatementTheyFollow() {
        val nov = BillStatement(1, 10, d(8, 11), d(28, 11), 5_000_00)
        val dec = BillStatement(2, 10, d(8), d(28), 7_000_00)
        val other = BillStatement(3, 20, d(10), d(30), 1_000_00)
        val m = BillMatcher.match(
            listOf(nov, dec, other),
            listOf(
                BillPayment(100, 5_000_00, d(20, 11), 10),
                BillPayment(101, 3_000_00, d(15), 10),
                BillPayment(102, 4_000_00, d(20), 10),
                BillPayment(103, 1_000_00, d(1), 20), // before card 20's statement: not this one
            ),
        )
        assertEquals(listOf(100L), m[1])
        assertEquals(listOf(101L, 102L), m[2])
        assertNull(m[3])
    }

    @Test fun bankDebitOfTheSameAmountIsTheFallback() {
        val a = BillStatement(1, 10, d(8), d(28), 7_000_00)
        val b = BillStatement(2, null, d(10), d(30), 2_345_50)
        val m = BillMatcher.match(
            listOf(a, b),
            listOf(
                BillPayment(200, 2_345_00, d(25), null), // within ₹1
                BillPayment(201, 7_000_00, d(26), null),
                BillPayment(202, 7_000_00, d(27), null), // the same debit can't pay two bills
            ),
        )
        assertEquals(listOf(201L), m[1])
        assertEquals(listOf(200L), m[2])
    }

    // Bill reminders from bill-payment apps, as they arrive in Gmail (names left out).
    private val credFederal = "Important : New bill for your Federal Bank card XXXX-1959 is here. Customer, your credit card bill for June " +
        "has been generated Federal Bank •••• 1959 bill summary total amount due ₹11,152.73 minimum due ₹557.64 due date July 13, 2026 " +
        "bill generated on Jun 24, 2026 pay before the due date Pay now paying on CRED comes with perks"
    private val kiwiIcici = "Your ICICI Bank Credit Card Bill is due on 16-07-2026. Pay your bill effortlessly on Kiwi. The bill for your " +
        "ICICI Bank Credit Card xxxx-3007 is here. Total amount due: ₹26984.61 Payment due date: 16-07-2026 1,575 HDFC Bank Pay now"

    @Test fun credBillReminder() {
        val s = StatementParser.parse(credFederal, "CRED <protect@cred.club>", LocalDate.of(2026, 6, 25))!!
        assertEquals("Federal", s.bank)
        assertEquals("1959", s.cardLast4)
        assertEquals(1_115_273L, s.totalDuePaise)
        assertEquals(LocalDate.of(2026, 7, 13), s.dueDate)
        assertEquals(LocalDate.of(2026, 6, 24), s.statementDate)
    }

    @Test fun credBillReminderForEachBank() {
        val hdfc = StatementParser.parse(
            "Important : New smart statement for your HDFC Bank card XXXX-1537 is here. Customer, your credit card bill for June has been " +
                "generated HDFC Bank •••• 1537 bill summary total amount due ₹2,719.00 minimum due ₹200.00 due date July 08, 2026 " +
                "bill generated on Jun 17, 2026 paying on CRED",
            "CRED <protect@cred.club>", LocalDate.of(2026, 6, 18),
        )!!
        assertEquals("HDFC", hdfc.bank)
        assertEquals("1537", hdfc.cardLast4)
        assertEquals(271_900L, hdfc.totalDuePaise)
        assertEquals(LocalDate.of(2026, 7, 8), hdfc.dueDate)
        assertEquals(LocalDate.of(2026, 6, 17), hdfc.statementDate)
        val yes = StatementParser.parse(
            "Important : New bill for your YES Bank card XXXX-1662 is here. Customer, your credit card bill for June has been generated " +
                "YES Bank •••• 1662 bill summary total amount due ₹34,063.68 minimum due ₹681.27 due date July 10, 2026 " +
                "bill generated on Jun 19, 2026 paying on CRED",
            "CRED <protect@cred.club>", LocalDate.of(2026, 6, 20),
        )!!
        assertEquals("Yes Bank", yes.bank)
        assertEquals("1662", yes.cardLast4)
        assertEquals(LocalDate.of(2026, 7, 10), yes.dueDate)
    }

    @Test fun kiwiReminderTakesTheCardsBankNotAnOfferBanner() {
        val s = StatementParser.parse(kiwiIcici, "Kiwi <hello@gokiwi.in>", LocalDate.of(2026, 6, 28))!!
        assertEquals("ICICI", s.bank)
        assertEquals("3007", s.cardLast4)
        assertEquals(2_698_461L, s.totalDuePaise)
        assertEquals(LocalDate.of(2026, 7, 16), s.dueDate)
    }

    @Test fun rewardPointsStatementIsNotABill() {
        val text = "E-statement: You have 140 Points worth Rs.35 as on 30, June 2026. Dear Customer, Membership ID: XXXXX7589. " +
            "Here is your Reward Point E-Statement for the month of Jun 2026. Reward Point Summary"
        assertNull(StatementParser.parse(text, "SBI Card <statements@sbicard.com>", LocalDate.of(2026, 7, 26)))
        assertEquals(true, StatementParser.isNotACardBill(text))
    }
}
