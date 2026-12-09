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

    private fun paytmSuccess(fund: String, amount: String, id: String) =
        "Your Investments are successful. ₹$amount Investment Successful Hi Test User, Your investment request has been successfully " +
            "processed. Please find the transaction details below: $fund SIP Transaction ID: $id Important Allotment Info: Your mutual " +
            "fund units will reflect in your portfolio shortly."

    @Test fun theOrderEmailIsTheRecordWhicheverArrivesFirst() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        // Bank debit first, then its order email.
        assertTrue(repo.ingestMessage(bseDebit("10000.00"), "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-1>"))
        assertFalse(repo.ingestMessage(paytmOrder("HSBC Small Cap Fund Direct-Growth", "10,000", "P-MF-TEST-2"), "alerts@paytmmoney.com", t0 + 3_600_000, Sources.EMAIL, "email:<ptm-2>"))
        // Order email first, then its bank debit.
        assertTrue(repo.ingestMessage(paytmOrder("PGIM India Midcap Fund Direct-Growth", "10,000", "P-MF-TEST-3"), "alerts@paytmmoney.com", t0 + 10 * day, Sources.EMAIL, "email:<ptm-3>"))
        assertFalse(repo.ingestMessage(bseDebit("10000.00").replace("TXVN", "TXVM"), "alerts@axisbank.com", t0 + 10 * day + 3_600_000, Sources.EMAIL, "email:<axis-2>"))
        val all = investments().sortedBy { it.timestamp }
        assertEquals(2, all.size)
        assertEquals(listOf("email:<ptm-2>", "email:<ptm-3>"), all.map { it.sourceKey })
        assertEquals(listOf("P-MF-TEST-2", "P-MF-TEST-3"), all.map { it.reference })
        assertEquals(listOf(t0 + 3_600_000, t0 + 10 * day), all.map { it.timestamp })
        for (t in all) {
            assertTrue(t.rawText.startsWith("Order Sent to AMC"))
            assertNotNull(t.accountId)
            assertEquals(1, db.txnDao().getMatchesFor(t.id).size)
        }
        // The order's success email later is the same purchase.
        assertFalse(repo.ingestMessage(paytmSuccess("HSBC Small Cap Fund Direct-Growth", "10,000", "P-MF-TEST-2"), "alerts@paytmmoney.com", t0 + day, Sources.EMAIL, "email:<ptm-2s>"))
        assertEquals(2, investments().size)
    }

    @Test fun cleanUpMakesTheOrderEmailTheRecordOfADebitStoredFirst() = runBlocking {
        assertTrue(repo.ingestMessage(bseDebit("10000.00"), "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-1>"))
        val d = investments().single()
        // How earlier builds stored it: the debit, named after the fund, with the order's emails as matches.
        db.txnDao().addMatch(SourceMatch("email:<ptm-2s>", d.id, Sources.EMAIL, paytmSuccess("HSBC Small Cap Fund Direct-Growth", "10,000", "P-MF-TEST-2")))
        db.txnDao().addMatch(SourceMatch("email:<ptm-2>", d.id, Sources.EMAIL, paytmOrder("HSBC Small Cap Fund Direct-Growth", "10,000", "P-MF-TEST-2")))
        db.txnDao().update(d.copy(merchant = "HSBC Small Cap Fund Direct - Growth"))
        assertEquals(1, repo.promotePlatformEmails())
        val t = investments().single()
        assertEquals(d.id, t.id)
        assertEquals("email:<ptm-2>", t.sourceKey)
        assertTrue(t.rawText.startsWith("Order Sent to AMC"))
        assertEquals("P-MF-TEST-2", t.reference)
        assertEquals("HSBC Small Cap Fund Direct - Growth", t.merchant)
        assertEquals(d.accountId, t.accountId)
        assertEquals(setOf("email:<axis-1>", "email:<ptm-2s>"), db.txnDao().getMatchesFor(t.id).map { it.sourceKey }.toSet())
        // Run again: nothing left to change, and reading the emails again adds nothing.
        assertEquals(0, repo.promotePlatformEmails())
        assertFalse(repo.ingestMessage(bseDebit("10000.00"), "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-1>", ignoreRead = true))
        assertEquals(1, investments().size)
    }

    @Test fun orderAndItsSuccessEmailAreOnePurchase() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        val nn50 = "ICICI Prudential Nifty Next 50 Index Direct-Growth"
        val small = "HDFC Small Cap Fund Direct-Growth"
        // Two same-amount SIPs: both orders, both bank debits, then both "successful" emails a day later.
        assertTrue(repo.ingestMessage(paytmOrder(nn50, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0, Sources.EMAIL, "email:<o-1>"))
        assertTrue(repo.ingestMessage(paytmOrder(small, "5,000", "P-MF-HDFC-C-2"), "alerts@paytmmoney.com", t0 + 60_000, Sources.EMAIL, "email:<o-2>"))
        assertFalse(repo.ingestMessage(bseDebit("5000.00"), "alerts@axisbank.com", t0 + 3_600_000, Sources.EMAIL, "email:<axis-1>"))
        assertFalse(repo.ingestMessage(bseDebit("5000.00").replace("TXVN", "TXVM"), "alerts@axisbank.com", t0 + 3_700_000, Sources.EMAIL, "email:<axis-2>"))
        assertFalse(repo.ingestMessage(paytmSuccess(nn50, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0 + day, Sources.EMAIL, "email:<s-1>"))
        assertFalse(repo.ingestMessage(paytmSuccess(small, "5,000", "P-MF-HDFC-C-2"), "alerts@paytmmoney.com", t0 + day, Sources.EMAIL, "email:<s-2>"))
        val all = investments()
        assertEquals(2, all.size)
        assertTrue(all.all { it.accountId != null })
        // A third, later SIP of one of the funds is a new purchase.
        assertTrue(repo.ingestMessage(paytmSuccess(nn50, "5,000", "P-MF-ICIPR-C-9"), "alerts@paytmmoney.com", t0 + 30 * day, Sources.EMAIL, "email:<s-9>"))
        assertEquals(3, investments().size)
    }

    @Test fun successEmailWithoutTheBankDebitIsNotASecondPurchase() = runBlocking {
        val fund = "ICICI Prudential Nifty Next 50 Index Direct-Growth"
        assertTrue(repo.ingestMessage(paytmOrder(fund, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0, Sources.EMAIL, "email:<o-1>"))
        assertFalse(repo.ingestMessage(paytmSuccess(fund, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0 + 86_400_000, Sources.EMAIL, "email:<s-1>"))
        assertEquals(1, investments().size)
        // Read again by the platform pass: still one.
        assertFalse(repo.ingestMessage(paytmSuccess(fund, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0 + 86_400_000, Sources.EMAIL, "email:<s-1>", ignoreRead = true))
        assertEquals(1, investments().size)
    }

    @Test fun ordersStoredTwiceByTheLastBuildAreMerged() = runBlocking {
        val day = 24 * 60 * 60 * 1000L
        val nn50 = "ICICI Prudential Nifty Next 50 Index Direct-Growth"
        val small = "HDFC Small Cap Fund Direct-Growth"
        val txns = db.txnDao()
        // NN50: order merged with its debit, and its success email stored as a second purchase.
        assertTrue(repo.ingestMessage(paytmOrder(nn50, "5,000", "P-MF-ICIPR-C-1"), "alerts@paytmmoney.com", t0, Sources.EMAIL, "email:<o-1>"))
        assertFalse(repo.ingestMessage(bseDebit("5000.00"), "alerts@axisbank.com", t0 + 3_600_000, Sources.EMAIL, "email:<axis-1>"))
        // Small cap: its success email paired by mistake with another, unnamed debit.
        assertTrue(repo.ingestMessage(paytmOrder(small, "5,000", "P-MF-HDFC-C-2"), "alerts@paytmmoney.com", t0 + 60_000, Sources.EMAIL, "email:<o-2>"))
        assertFalse(repo.ingestMessage(bseDebit("5000.00").replace("TXVN", "TXVM"), "alerts@axisbank.com", t0 + 3_700_000, Sources.EMAIL, "email:<axis-2>"))
        val other = txns.getBySourceKey("email:<o-2>")!!
        val stray = repo.ingestMessage(bseDebit("5000.00").replace("TXVN", "TXVQ"), "alerts@axisbank.com", t0 + 3_800_000, Sources.EMAIL, "email:<axis-3>")
        assertTrue(stray)
        val axis3 = txns.getBySourceKey("email:<axis-3>")!!
        txns.addMatch(SourceMatch("email:<s-2>", axis3.id, Sources.EMAIL, paytmSuccess(small, "5,000", "P-MF-HDFC-C-2")))
        txns.update(axis3.copy(merchant = "HDFC Small Cap Fund Direct - Growth"))
        txns.insert(Txn(amountPaise = 5_000_00, isIncome = false, timestamp = t0 + day, merchant = "ICICI Prudential Nifty Next 50 Index Direct - Growth",
            category = "Investments", needsReview = false, accountId = null, mode = "OTHER", source = Sources.EMAIL, sourceKey = "email:<s-1>",
            reference = "P-MF-ICIPR-C-1", rawText = paytmSuccess(nn50, "5,000", "P-MF-ICIPR-C-1")))
        assertEquals(4, investments().size)

        assertEquals(2, repo.mergeDuplicatePlatformOrders())
        val after = investments()
        assertEquals(3, after.size)
        assertNull("success email stored as a purchase", txns.getBySourceKey("email:<s-1>"))
        assertTrue(txns.wasMatched("email:<s-1>"))
        assertEquals(other.id, txns.getMatch("email:<s-2>")!!.txnId)
        assertTrue("stray debit keeps no fund name", txns.get(axis3.id)!!.merchant != "HDFC Small Cap Fund Direct - Growth")
        // Running it again changes nothing.
        assertEquals(0, repo.mergeDuplicatePlatformOrders())
    }

    private val herGroww = allotment("MAHINDRA MANULIFE FLEXI CAP YOJANA", "4,999.75", "GME0001TESTH").replace("Hello Test User", "Hello Priya Nair")
    private val hisOrder = paytmOrder("HDFC Small Cap Fund Direct-Growth", "5,000", "P-MF-HDFC-C-7").replace("Hi Test User", "Hi Arun Kumar")
    private val hisDebit = "Debit transaction alert for Axis Bank A/c. Dear Arun Kumar, Your A/c no. XX1234 has been debited with INR 5000.00 by ACH-DR-BD-BSE Limited-TXVZ."

    @Test fun aFamilyMembersFundPurchaseIsNotPaidByYourDebit() = runBlocking {
        assertTrue(repo.ingestMessage(herGroww, "noreply@groww.in", t0, Sources.EMAIL, "email:<groww-h>"))
        assertTrue(repo.ingestMessage(hisOrder, "alerts@paytmmoney.com", t0 + 60_000, Sources.EMAIL, "email:<ptm-7>"))
        assertFalse(repo.ingestMessage(hisDebit, "alerts@axisbank.com", t0 + 3_600_000, Sources.EMAIL, "email:<axis-7>"))
        val all = investments()
        assertEquals(2, all.size)
        assertNull(all.single { it.merchant.startsWith("Mahindra") }.accountId)
        assertNotNull(all.single { it.merchant.startsWith("HDFC Small Cap") }.accountId)
    }

    @Test fun cleanUpUnpairsAFamilyMembersPurchaseFromYourDebit() = runBlocking {
        val txns = db.txnDao()
        // What the last build stored: your debit first, then her Groww email paired with it, and
        // your own Paytm order recorded again on its own.
        assertTrue(repo.ingestMessage(hisDebit, "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-7>"))
        val debit = txns.getBySourceKey("email:<axis-7>")!!
        txns.addMatch(SourceMatch("email:<groww-h>", debit.id, Sources.EMAIL, herGroww))
        txns.update(debit.copy(merchant = "Mahindra Manulife Flexi Cap Yojana"))
        txns.insert(Txn(amountPaise = 5_000_00, isIncome = false, timestamp = t0 + 60_000, merchant = "HDFC Small Cap Fund Direct - Growth",
            category = "Investments", needsReview = false, accountId = null, mode = "OTHER", source = Sources.EMAIL, sourceKey = "email:<ptm-7>",
            reference = "P-MF-HDFC-C-7", rawText = hisOrder))
        assertTrue(repo.mergeDuplicatePlatformOrders() >= 2)
        val all = investments()
        assertEquals(2, all.size)
        val his = all.single { it.merchant.startsWith("HDFC Small Cap") }
        assertNotNull("your debit pays your own order", his.accountId)
        val hers = all.single { it.merchant.startsWith("Mahindra") }
        assertNull(hers.accountId)
        assertEquals(4_999_75L, hers.amountPaise)
        assertEquals(0, repo.mergeDuplicatePlatformOrders())
    }
}
