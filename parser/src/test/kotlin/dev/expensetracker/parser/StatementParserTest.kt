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
}
