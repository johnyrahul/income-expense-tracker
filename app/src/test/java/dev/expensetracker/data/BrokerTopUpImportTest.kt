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

/**
 * Paytm Money trading-account top-ups: "Funds Added Successfully" is an investment, merged with the
 * bank's UPI debit to Paytm Money; a "Payment ... Failed" top-up's debit is money coming back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrokerTopUpImportTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    private val t0 = 1_796_000_000_000L
    private val failedAt = t0
    private val addedAt = t0 + 82_000

    private val added = "Funds Added Successfully – You’re All Set!. ₹10,147.98 Payment successful Hello Test User, Your payment was " +
        "successful, and the funds have been added to your Trading account. ₹10,147.98 added successfully at 25/11/2026 09:56. " +
        "You can now proceed with your trade or investment without any delay. Happy investing with Paytm Money! " +
        "Reference Number: EQIN202611250000000001 Date: 25 November 2026 © Paytm Money Limited. All Rights Reserved."
    private val failed = "Payment to Trading Account Failed – Let’s Try Again. ₹10,147.98 Payment Failed Hello Test User, Unfortunately, " +
        "your recent attempt to add funds was unsuccessful. Your top-up request of ₹10,147.98 has failed at 25/11/2026 09:55 as you " +
        "authorised payment from a bank which is not registered with us. Reference Number: EQIN202611250000000002 via UPI " +
        "Note: Please be assured if money has been deducted, it would be refunded within 2-4 working days to your bank account. " +
        "© Paytm Money Limited. All Rights Reserved."
    private fun debit(account: String, ref: String) =
        "You have done a UPI txn. Check details!. Dear Customer, Greetings from HDFC Bank! Rs.10147.98 is debited from your account " +
            "ending $account towards VPA *************.brk@validicici (PAYTM MONEY LIMITED) on 25-11-26. UPI transaction reference no.: $ref."

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db, now = { t0 + 60_000 })
    }

    @After fun tearDown() = db.close()

    private suspend fun all() = db.txnDao().getAllWithAccounts()

    private suspend fun assertOneInvestmentAndOneRefundDue() {
        val rows = all()
        assertEquals(2, rows.size)
        val invested = rows.single { it.txn.category == "Investments" }
        assertEquals("Paytm Money trading account", invested.txn.merchant)
        assertEquals("1111", invested.account?.last4)
        assertFalse(invested.txn.needsReview)
        val failedRow = rows.single { it.txn.category == "Self Transfer" }
        assertEquals("Paytm Money top-up (failed)", failedRow.txn.merchant)
        assertEquals("2222", failedRow.account?.last4)
    }

    @Test fun debitsFirstThenTheBrokerEmails() = runBlocking {
        assertTrue(repo.ingestMessage(debit("2222", "111283000001"), "alerts@hdfcbank.bank.in", failedAt, Sources.EMAIL, "email:<hdfc-a>"))
        assertTrue(repo.ingestMessage(debit("1111", "111283000002"), "alerts@hdfcbank.bank.in", addedAt - 1_000, Sources.EMAIL, "email:<hdfc-b>"))
        // Without the broker's emails, a payment to Paytm Money is an investment.
        assertEquals(2, all().count { it.txn.category == "Investments" })
        assertFalse(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>"))
        assertFalse(repo.ingestMessage(failed, "exg.noreply@paytmmoney.com", failedAt, Sources.EMAIL, "email:<ptm-failed>"))
        assertOneInvestmentAndOneRefundDue()
        repo.repairEmailTransactions()
        assertOneInvestmentAndOneRefundDue()
    }

    @Test fun brokerEmailsFirstThenTheDebits() = runBlocking {
        assertTrue(repo.ingestMessage(failed, "exg.noreply@paytmmoney.com", failedAt, Sources.EMAIL, "email:<ptm-failed>"))
        assertTrue(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>"))
        assertFalse(repo.ingestMessage(debit("2222", "111283000001"), "alerts@hdfcbank.bank.in", failedAt, Sources.EMAIL, "email:<hdfc-a>"))
        assertFalse(repo.ingestMessage(debit("1111", "111283000002"), "alerts@hdfcbank.bank.in", addedAt - 1_000, Sources.EMAIL, "email:<hdfc-b>"))
        assertOneInvestmentAndOneRefundDue()
        repo.repairEmailTransactions()
        assertOneInvestmentAndOneRefundDue()
    }

    @Test fun topUpWithoutABankAlertIsAnInvestment() = runBlocking {
        assertTrue(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>"))
        val t = all().single().txn
        assertEquals("Investments", t.category)
        assertEquals(10_147_98L, t.amountPaise)
        assertNull(t.accountId)
        assertEquals("EQIN202611250000000001", t.reference)
    }

    @Test fun theBrokerEmailBecomesTheRecordOfItsDebit() = runBlocking {
        assertTrue(repo.ingestMessage(debit("1111", "111283000002"), "alerts@hdfcbank.bank.in", addedAt - 1_000, Sources.EMAIL, "email:<hdfc-b>"))
        assertFalse(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>"))
        val t = all().single().txn
        // Same as when the broker's email came first: its text, key and reference; the debit's account.
        assertEquals("email:<ptm-ok>", t.sourceKey)
        assertTrue(t.rawText.startsWith("Funds Added Successfully"))
        assertEquals("EQIN202611250000000001", t.reference)
        assertNotNull(t.accountId)
        assertEquals(listOf("email:<hdfc-b>"), db.txnDao().getMatchesFor(t.id).map { it.sourceKey })
        // Neither email adds it again.
        assertFalse(repo.ingestMessage(debit("1111", "111283000002"), "alerts@hdfcbank.bank.in", addedAt - 1_000, Sources.EMAIL, "email:<hdfc-b>", ignoreRead = true))
        assertFalse(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>", ignoreRead = true))
        assertEquals(1, all().size)
    }

    private val olderAdded = "Rs. 10,100.00 added successfully. ₹10,100.00 Payment successful Hello Test User, Your payment of ₹10,100.00 " +
        "is successful on 29/10/2026 18:06. You can now use this amount for investment. Happy investing with Paytm Money! " +
        "Reference Number: EQIN202610290000000001"
    private val olderFailed = "Rs. 10,100.00 payment failed. ₹10,100.00 Payment Failed Hello Investor, Your top up request of ₹10,100.00 " +
        "is failed on 29/10/2026 18:06 as you authorised payment from a bank which is not registered with us Hdfc Bank Account " +
        "Number: 50XXXXXXXX2222 Reference Number: EQIN202610290000000002 via UPI © Paytm Money Limited."
    private fun debit100(account: String, ref: String) = debit(account, ref).replace("10147.98", "10100.00")

    @Test fun olderTemplatesPairWithTheAccountTheyName() = runBlocking {
        // Two debits a minute apart; the failed email names the account it came from.
        assertTrue(repo.ingestMessage(debit100("1111", "111283000011"), "alerts@hdfcbank.bank.in", t0, Sources.EMAIL, "email:<hdfc-1>"))
        assertTrue(repo.ingestMessage(debit100("2222", "111283000012"), "alerts@hdfcbank.bank.in", t0 + 60_000, Sources.EMAIL, "email:<hdfc-2>"))
        assertFalse(repo.ingestMessage(olderFailed, "exg.noreply@paytmmoney.com", t0 - 30_000, Sources.EMAIL, "email:<ptm-f>"))
        assertFalse(repo.ingestMessage(olderAdded, "exg.noreply@paytmmoney.com", t0 + 30_000, Sources.EMAIL, "email:<ptm-a>"))
        val rows = all()
        assertEquals(2, rows.size)
        assertEquals("1111", rows.single { it.txn.category == "Investments" }.account?.last4)
        assertEquals("2222", rows.single { it.txn.category == "Self Transfer" }.account?.last4)
    }

    @Test fun anOldFailedTopUpWithNoDebitAddsNothing() = runBlocking {
        val old = TransactionRepository(db, now = { t0 + 30L * 24 * 60 * 60 * 1000 })
        assertFalse(old.ingestMessage(olderFailed, "exg.noreply@paytmmoney.com", t0, Sources.EMAIL, "email:<ptm-f>"))
        assertTrue(all().isEmpty())
    }

    @Test fun usersChoiceOnTheDebitIsKept() = runBlocking {
        assertTrue(repo.ingestMessage(debit("1111", "111283000002"), "alerts@hdfcbank.bank.in", addedAt - 1_000, Sources.EMAIL, "email:<hdfc-b>"))
        val d = all().single().txn
        repo.setCategory(d.id, "Transfers", rememberForMerchant = false)
        repo.renameMerchant(db.txnDao().get(d.id)!!, "Gold ETF")
        assertFalse(repo.ingestMessage(added, "exg.noreply@paytmmoney.com", addedAt, Sources.EMAIL, "email:<ptm-ok>", ignoreRead = true))
        val after = all().single().txn
        assertEquals("Transfers", after.category)
        assertEquals("Gold ETF", after.merchant)
        assertNotNull(after.accountId)
    }
}
