package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** A Gmail alert for a payment already imported from SMS is recorded as a match, not a second transaction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SourceMatchTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val t0 = 1_796_000_000_000L

    private val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345602 Not You? Call 18002586161"
    private val amazon = "Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON PAY INDIA on 2026-12-02:18:22:10. Avl Lmt: Rs.85,000.00"

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    @Test fun emailOfAnSmsPaymentIsAMatch() = runBlocking {
        assertTrue(repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.SMS, "sms:AD-HDFCBK:a"))
        val sms = db.txnDao().getBySource(Sources.SMS).single()

        // The same payment by email, a minute later: not added again, but remembered as seen.
        assertFalse(repo.ingestMessage(swiggy, "alerts@hdfcbank.net", t0 + 60_000, Sources.EMAIL, "email:<m1@hdfc>"))
        assertEquals(0, db.txnDao().getBySource(Sources.EMAIL).size)
        val match = repo.sourceMatches.first().single()
        assertEquals(sms.id, match.txnId)
        assertEquals(Sources.EMAIL, match.source)
        // The email's text is kept and shown on the SMS transaction.
        assertEquals(swiggy, repo.observeMatchedEmailText(sms.id).first())
        // A later sync skips it without parsing it again.
        assertTrue(repo.messageAlreadyImported("email:<m1@hdfc>"))

        // A payment only in Gmail is added as an email transaction.
        assertTrue(repo.ingestMessage(amazon, "alerts@hdfcbank.net", t0 + 120_000, Sources.EMAIL, "email:<m2@hdfc>"))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun readEmailIsNotReadAgain() = runBlocking {
        assertFalse(repo.messageAlreadyImported("email:<offer@bank>"))
        repo.markEmailRead("email:<offer@bank>")
        assertTrue(repo.messageAlreadyImported("email:<offer@bank>"))
        repo.forgetReadEmails()
        assertFalse(repo.messageAlreadyImported("email:<offer@bank>"))
    }

    @Test fun matchSavedWithoutTextGetsItOnReRead() = runBlocking {
        assertTrue(repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.SMS, "sms:AD-HDFCBK:b"))
        val sms = db.txnDao().getBySource(Sources.SMS).single()
        db.txnDao().addMatch(SourceMatch("email:<old@hdfc>", sms.id, Sources.EMAIL))
        assertTrue(repo.emailBodyMissing("email:<old@hdfc>"))
        assertTrue(repo.refreshEmailText("email:<old@hdfc>", swiggy, "alerts@hdfcbank.net"))
        assertFalse(repo.emailBodyMissing("email:<old@hdfc>"))
        assertEquals(swiggy, repo.observeMatchedEmailText(sms.id).first())
    }

    @Test fun lateEmailMatchesTheSms() = runBlocking {
        // No reference in this alert, so only amount, account and timing can match it.
        assertTrue(repo.ingestMessage(amazon, "AD-HDFCBK", t0, Sources.SMS, "sms:AD-HDFCBK:c"))
        val sms = db.txnDao().getBySource(Sources.SMS).single()
        // The bank's email arrives 4 hours later: still the same payment.
        assertFalse(repo.ingestMessage(amazon, "alerts@hdfcbank.net", t0 + 4 * 3_600_000L, Sources.EMAIL, "email:<late@hdfc>"))
        assertEquals(sms.id, repo.sourceMatches.first().single().txnId)
        assertEquals(0, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun mergeRepairFoldsAnEmailRowIntoTheSms() = runBlocking {
        assertTrue(repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.SMS, "sms:AD-HDFCBK:d"))
        val sms = db.txnDao().getBySource(Sources.SMS).single()
        // An email row stored separately by an older build (5 hours later).
        db.txnDao().insert(
            sms.copy(id = 0, source = Sources.EMAIL, sourceKey = "email:<old2@hdfc>", timestamp = t0 + 5 * 3_600_000L, merchant = "Swiggy", category = "Food"),
        )
        assertEquals(1, repo.mergeEmailDuplicatesOfSms())
        assertEquals(0, db.txnDao().getBySource(Sources.EMAIL).size)
        val merged = db.txnDao().getBySource(Sources.SMS).single()
        assertEquals("Food", merged.category)
        assertTrue(repo.messageAlreadyImported("email:<old2@hdfc>"))
        // Running it again changes nothing.
        assertEquals(0, repo.mergeEmailDuplicatesOfSms())
    }
}
