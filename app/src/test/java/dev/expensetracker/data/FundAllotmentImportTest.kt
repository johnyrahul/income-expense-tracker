package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** Groww "units allocated" emails become Investments, merged with the bank's debit when there is one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FundAllotmentImportTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_796_000_000_000L

    private fun allotment(fund: String, amount: String, order: String) =
        "SIP: Units allocated. Stay on top of your investments with Groww SIP status Hello Test User, It’s done! Mutual fund units " +
            "have been allocated to your portfolio. SCHEME NAME $fund - DIRECT PLAN - GROWTH SIP AMOUNT ₹$amount UNITS ALLOCATED 63.248 " +
            "NAV 79.0500 ORDER ID $order VIEW ORDER"

    private val pgim = allotment("PGIM INDIA MIDCAP OPPORTUNITIES FUND", "4,999.75", "GME0001TESTA")
    private val flexi = allotment("MAHINDRA MANULIFE FLEXI CAP YOJANA", "4,999.75", "GME0001TESTB")
    private fun bankDebit(ref: String) =
        "You have done a UPI txn. Dear Customer, Rs.5000.00 is debited from your account ending 1234 towards VPA groww.autopay@testbank (Groww) on 02-12-26. UPI transaction reference no.: $ref."

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun investments() = db.txnDao().getAllWithAccounts().map { it.txn }.filter { it.category == "Investments" }

    @Test fun allotmentWithoutABankAlertIsAnInvestment() = runBlocking {
        assertTrue(repo.ingestMessage(pgim, "noreply@groww.in", t0, Sources.EMAIL, "email:<groww-1>"))
        val t = investments().single()
        assertEquals("PGIM India Midcap Opportunities Fund", t.merchant)
        assertEquals(4_999_75L, t.amountPaise)
        assertFalse(t.isIncome)
        assertFalse(t.needsReview)
        assertNull(t.accountId)
        // Read again (a rescan, or the repair after an update): still one, untouched.
        assertFalse(repo.ingestMessage(pgim, "noreply@groww.in", t0, Sources.EMAIL, "email:<groww-1>"))
        repo.repairEmailTransactions()
        assertEquals("PGIM India Midcap Opportunities Fund", investments().single().merchant)
    }

    @Test fun bankDebitFirstThenAllotmentIsOnePayment() = runBlocking {
        assertTrue(repo.ingestMessage(bankDebit("111111111111"), "AD-HDFCBK", t0, Sources.EMAIL, "email:<bank-1>"))
        assertTrue(repo.ingestMessage(bankDebit("222222222222"), "AD-HDFCBK", t0 + 60_000, Sources.EMAIL, "email:<bank-2>"))
        assertFalse(repo.ingestMessage(pgim, "noreply@groww.in", t0 + day, Sources.EMAIL, "email:<groww-1>"))
        assertFalse(repo.ingestMessage(flexi, "noreply@groww.in", t0 + day + 60_000, Sources.EMAIL, "email:<groww-2>"))
        val all = investments()
        assertEquals(2, all.size)
        assertEquals(setOf("PGIM India Midcap Opportunities Fund", "Mahindra Manulife Flexi Cap Yojana"), all.map { it.merchant }.toSet())
        assertTrue(all.all { it.amountPaise == 5_000_00L && it.accountId != null })
        // The repair keeps the fund names.
        repo.repairEmailTransactions()
        assertEquals(setOf("PGIM India Midcap Opportunities Fund", "Mahindra Manulife Flexi Cap Yojana"), investments().map { it.merchant }.toSet())
    }

    @Test fun allotmentFirstThenBankDebitIsOnePayment() = runBlocking {
        assertTrue(repo.ingestMessage(pgim, "noreply@groww.in", t0 + day, Sources.EMAIL, "email:<groww-1>"))
        assertFalse(repo.ingestMessage(bankDebit("111111111111"), "AD-HDFCBK", t0, Sources.EMAIL, "email:<bank-1>"))
        val t = investments().single()
        assertEquals("PGIM India Midcap Opportunities Fund", t.merchant)
        assertNotNull("the bank alert tells which account paid", t.accountId)
        // A second SIP debit of the same amount has no allotment left to match: a payment of its own.
        assertTrue(repo.ingestMessage(bankDebit("222222222222"), "AD-HDFCBK", t0 + 60_000, Sources.EMAIL, "email:<bank-2>"))
        assertEquals(2, investments().size)
    }

    private fun paytmOrder(fund: String, amount: String, id: String) =
        "Order Sent to AMC. ₹$amount Order Sent to AMC Hi Test User, Your below investment has been successfully placed with the AMC. " +
            "$fund SIP AMC usually takes 4-5 business days to confirm the investment. Transaction ID: $id"
    private fun bseDebit(amount: String) =
        "Debit transaction alert for Axis Bank A/c. Your A/c no. XX1234 has been debited with INR $amount by ACH-DR-BD-BSE Limited-TXVN."

    @Test fun paytmOrderAloneIsTheInvestment() = runBlocking {
        assertTrue(repo.ingestMessage(paytmOrder("HDFC Small Cap Fund Direct- Growth", "5,000", "P-MF-TEST-1"), "alerts@paytmmoney.com", t0, Sources.EMAIL, "email:<ptm-1>"))
        val t = investments().single()
        assertEquals("HDFC Small Cap Fund Direct - Growth", t.merchant)
        assertEquals(5_000_00L, t.amountPaise)
        assertEquals("P-MF-TEST-1", t.reference)
    }

    @Test fun paytmOrderAndBseDebitAreOnePaymentEitherWay() = runBlocking {
        // Debit first, then two same-amount orders and one more debit.
        assertTrue(repo.ingestMessage(bseDebit("10000.00"), "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-1>"))
        assertFalse(repo.ingestMessage(paytmOrder("HSBC Small Cap Fund Direct-Growth", "10,000", "P-MF-TEST-2"), "alerts@paytmmoney.com", t0 + 3_600_000, Sources.EMAIL, "email:<ptm-2>"))
        assertTrue(repo.ingestMessage(paytmOrder("PGIM India Midcap Fund Direct-Growth", "10,000", "P-MF-TEST-3"), "alerts@paytmmoney.com", t0 + 3_700_000, Sources.EMAIL, "email:<ptm-3>"))
        assertFalse(repo.ingestMessage(bseDebit("10000.00").replace("TXVN", "TXVM"), "alerts@axisbank.com", t0 + 3_800_000, Sources.EMAIL, "email:<axis-2>"))
        val all = investments()
        assertEquals(2, all.size)
        assertEquals(setOf("HSBC Small Cap Fund Direct - Growth", "PGIM India Midcap Fund Direct - Growth"), all.map { it.merchant }.toSet())
        assertTrue(all.all { it.accountId != null })
        repo.repairEmailTransactions()
        assertEquals(setOf("HSBC Small Cap Fund Direct - Growth", "PGIM India Midcap Fund Direct - Growth"), investments().map { it.merchant }.toSet())
    }

    @Test fun debitNamedByAnEarlierBuildIsNotDoubledWhenItsOrderIsReadAgain() = runBlocking {
        assertTrue(repo.ingestMessage(bseDebit("5000.00"), "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-1>"))
        // Earlier builds only renamed the debit, keeping no link to the order email.
        val d = investments().single()
        db.txnDao().update(d.copy(merchant = "HDFC Small Cap Fund Direct - Growth"))
        assertFalse(repo.ingestMessage(paytmOrder("HDFC Small Cap Fund Direct- Growth", "5,000", "P-MF-TEST-1"), "alerts@paytmmoney.com", t0 + 3_600_000, Sources.EMAIL, "email:<ptm-1>", ignoreRead = true))
        assertEquals(1, investments().size)
    }
}
