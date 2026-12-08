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

    @Test fun addOnAlertsInTwoMailboxesAreOnePayment() = runBlocking {
        // The card holder's copy, in their Gmail.
        val holder = "Your add-on made a transaction. Alex made a transaction on their add-on Bank Federal Credit Card on 2026-12-08 15:50:59 " +
            "Amount ₹245.00 Merchant Acme Bakery You can view the complete transaction history anytime on the app."
        // The add-on holder's own alert, in their Gmail (another Message-ID).
        val addOn = "Your transaction was successful. Your payment on 08-12-2026 at 03:50 PM using your Bank Federal RuPay Credit Card ending in 4321 " +
            "has been successfully processed. Amount ₹245.00 Merchant Acme Bakery Not you?"
        assertTrue(repo.ingestMessage(holder, "cards@federalbank.co.in", t0, Sources.EMAIL, "email:<a@fed>"))
        assertFalse(repo.ingestMessage(addOn, "cards@federalbank.co.in", t0 + 20_000, Sources.EMAIL, "email:<b@fed>"))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)

        // Another ₹245 at the same shop ten minutes later is a second payment.
        val later = addOn.replace("03:50 PM", "04:00 PM")
        assertTrue(repo.ingestMessage(later, "cards@federalbank.co.in", t0 + 600_000, Sources.EMAIL, "email:<c@fed>"))
        assertEquals(2, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    private val holderAlert = "Your add-on made a transaction. Alex made a transaction on their add-on Bank Federal Credit Card on 2026-12-07 10:24:41 " +
        "Amount ₹320.00 Merchant Acme Stores You can view the complete transaction history anytime on the app."
    private val addOnAlert = "Your transaction was successful. Your payment on 07-12-2026 at 10:24 AM using your Bank Federal RuPay Credit Card ending in 4321 " +
        "has been successfully processed. Amount ₹320.00 Merchant Acme Stores Not you?"

    /** What an older build stored: the add-on holder's alert as a second transaction. */
    private suspend fun storedTwice(): Pair<Txn, Txn> {
        assertTrue(repo.ingestMessage(holderAlert, "cards@federalbank.co.in", t0, Sources.EMAIL, "email:<h@fed>"))
        val first = db.txnDao().getBySourceKey("email:<h@fed>")!!
        val id = db.txnDao().insert(first.copy(id = 0, sourceKey = "email:<o@fed>", rawText = addOnAlert, timestamp = t0 + 5_000))
        return first to db.txnDao().get(id)!!
    }

    @Test fun copiesFromTwoMailboxesConvergeToOne() = runBlocking {
        val (first, second) = storedTwice()
        // A payment only one mailbox reported stays.
        val alone = addOnAlert.replace("10:24 AM", "06:10 PM").replace("320.00", "99.00")
        assertTrue(repo.ingestMessage(alone, "cards@federalbank.co.in", t0 + 3_600_000, Sources.EMAIL, "email:<x@fed>"))
        assertEquals(3, db.txnDao().getBySource(Sources.EMAIL).size)

        assertEquals(1, repo.mergeDuplicateEmails())
        val left = db.txnDao().getBySource(Sources.EMAIL)
        assertEquals(setOf(first.id, left.single { it.sourceKey == "email:<x@fed>" }.id), left.map { it.id }.toSet())
        // The merged email is remembered, so a sync doesn't add it back, and its text is kept.
        assertTrue(repo.messageAlreadyImported(second.sourceKey))
        assertFalse(repo.ingestMessage(addOnAlert, "cards@federalbank.co.in", t0 + 5_000, Sources.EMAIL, second.sourceKey, ignoreRead = true))
        assertEquals(first.id, db.txnDao().getMatch(second.sourceKey)!!.txnId)
        // Running it again changes nothing.
        assertEquals(0, repo.mergeDuplicateEmails())
        assertEquals(2, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun samePriceAMinuteApartIsNotMerged() = runBlocking {
        assertTrue(repo.ingestMessage(holderAlert, "cards@federalbank.co.in", t0, Sources.EMAIL, "email:<h@fed>"))
        val later = addOnAlert.replace("10:24 AM", "10:40 AM")
        assertTrue(repo.ingestMessage(later, "cards@federalbank.co.in", t0 + 960_000, Sources.EMAIL, "email:<o@fed>"))
        assertEquals(0, repo.mergeDuplicateEmails())
        assertEquals(2, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun emailStoredAsBlankPaddingIsReadAgain() = runBlocking {
        val subjectOnly = "INR 74765.31 was debited from your A/c no. XX1234.. " + " \r\n".repeat(500)
        assertTrue(repo.ingestMessage(subjectOnly, "alerts@axis.bank.in", t0, Sources.EMAIL, "email:<axis@1>"))
        assertTrue(repo.emailBodyMissing("email:<axis@1>"))
        val full = "INR 74765.31 was debited from your A/c no. XX1234. Amount Debited: INR 74765.31 Account Number: XX1234 " +
            "Date & Time: 04-12-26, 08:25:02 IST Transaction Info: UPI/P2M/670400000001/CRED Club If this transaction was not initiated by you: call us."
        assertTrue(repo.refreshEmailText("email:<axis@1>", full, "alerts@axis.bank.in"))
        val t = db.txnDao().getBySourceKey("email:<axis@1>")!!
        assertEquals("CRED Club", t.merchant)
        assertEquals(dev.expensetracker.parser.Categorizer.CARD_BILL, t.category)
    }
}
