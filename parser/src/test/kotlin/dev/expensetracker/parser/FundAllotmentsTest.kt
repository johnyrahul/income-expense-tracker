package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fund platforms' "units allocated" emails (Groww templates, as the app reads them). */
class FundAllotmentsTest {

    private val sip = "SIP: Units allocated. Stay on top of your investments with Groww SIP status Hello Test User, It’s done! " +
        "Mutual fund units have been allocated to your portfolio. SCHEME NAME PGIM INDIA MIDCAP OPPORTUNITIES FUND - DIRECT PLAN - " +
        "GROWTH OPTION - GROWTH SIP AMOUNT ₹4,999.75 UNITS ALLOCATED 63.248 NAV 79.0500 ORDER ID GME261202000000ABCDEFGHI VIEW ORDER"

    @Test fun sipNamesTheFundAndAmount() {
        val a = FundAllotments.parse(sip)!!
        assertEquals(4_999_75L, a.amountPaise)
        assertEquals("PGIM India Midcap Opportunities Fund", a.fund)
        assertEquals("GME261202000000ABCDEFGHI", a.orderId)
        assertTrue(a.isSip)
    }

    @Test fun oneTimePurchaseAndTableText() {
        val a = FundAllotments.parse(
            "One-time investment: Units allocated. | Order status | | Hello Test User, It’s done! Mutual fund units have been allocated " +
                "to your portfolio. | | SCHEME NAME | Groww Liquid Fund Direct Growth | | INVESTMENT AMOUNT | ₹2,000.00 | | " +
                "UNITS ALLOCATED | 0.717 | | NAV | 2788.3680 | | ORDER ID | GLMP2611231736211656 |",
        )!!
        assertEquals(2_000_00L, a.amountPaise)
        assertEquals("Groww Liquid Fund", a.fund)
        assertEquals("GLMP2611231736211656", a.orderId)
        assertFalse(a.isSip)
    }

    @Test fun capitalisesAllCapsNamesButKeepsAcronyms() {
        val a = FundAllotments.parse(sip.replace("PGIM INDIA MIDCAP OPPORTUNITIES FUND - DIRECT PLAN - GROWTH OPTION - GROWTH", "MAHINDRA MANULIFE FLEXI CAP YOJANA - DIRECT PLAN - GROWTH"))!!
        assertEquals("Mahindra Manulife Flexi Cap Yojana", a.fund)
        val b = FundAllotments.parse(sip.replace("PGIM INDIA MIDCAP OPPORTUNITIES FUND - DIRECT PLAN - GROWTH OPTION - GROWTH", "Groww Nifty EV & New Age Automotive ETF FoF Direct Growth"))!!
        assertEquals("Groww Nifty EV & New Age Automotive ETF FoF", b.fund)
    }

    @Test fun remindersAndOtherEmailsAreNotAllotments() {
        assertNull(FundAllotments.parse("SIP: Instalment due in 2 days. Upcoming SIP instalment Hello Test User, Heads up! Your next SIP instalment will be deducted in 2 days. SCHEME NAME Groww Liquid Fund Direct Growth SIP AMOUNT ₹1,000"))
        assertNull(FundAllotments.parse("Rs.1.00 is debited from your account ending 1234 towards VPA groww@upi (Groww) on 24-11-26."))
        assertNull(FundOrders.parse(sip))
    }

    @Test fun bankDebitIncludesStampDuty() {
        assertTrue(FundAllotments.paidBy(4_999_75L, 5_000_00L))
        assertTrue(FundAllotments.paidBy(2_000_00L, 2_000_00L))
        assertFalse(FundAllotments.paidBy(4_999_75L, 5_010_00L))
        assertFalse(FundAllotments.paidBy(5_000_00L, 4_999_75L))
    }
}
