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

    @Test fun addOnPairsStoredBeforeMatchingAreMerged() = runBlocking {
        val holder = "Your add-on made a transaction. Alex made a transaction on their add-on Bank Federal Credit Card on 2026-12-08 15:50:59 " +
            "Amount ₹245.00 Merchant Acme Bakery You can view the complete transaction history anytime on the app."
        val addOn = "Your transaction was successful. Your payment on 08-12-2026 at 03:50 PM using your Bank Federal RuPay Credit Card ending in 4321 " +
            "has been successfully processed. Amount ₹245.00 Merchant Acme Bakery Not you?"
        // Both stored, as an earlier build did, plus a real second payment ten minutes later.
        assertTrue(repo.ingestMessage(holder, "cards@federalbank.co.in", t0, Sources.EMAIL, "email:<a@fed>"))
        val dao = db.txnDao()
        val kept = dao.getBySource(Sources.EMAIL).single()
        dao.insert(kept.copy(id = 0, sourceKey = "email:<b@fed>", rawText = addOn, timestamp = t0 + 20_000))
        val later = addOn.replace("03:50 PM", "04:00 PM")
        assertTrue(repo.ingestMessage(later, "cards@federalbank.co.in", t0 + 600_000, Sources.EMAIL, "email:<c@fed>"))
        assertEquals(3, dao.getBySource(Sources.EMAIL).size)

        assertEquals(1, repo.mergeDuplicateEmailTransactions())
        val left = dao.getBySource(Sources.EMAIL)
        assertEquals(listOf("email:<a@fed>", "email:<c@fed>"), left.map { it.sourceKey })
        // The removed copy isn't added again by the next sync, and running again changes nothing.
        assertTrue(repo.messageAlreadyImported("email:<b@fed>", ignoreRead = true))
        assertEquals(0, repo.mergeDuplicateEmailTransactions())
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

    private val iciciAlert = "Transaction alert for your ICICI Bank Credit Card. ICICI Bank Online Dear Customer, Your ICICI Bank Credit Card XX1234 has been " +
        "used for a transaction of INR 1,064.21 on Dec 12, 2026 at 07:21:09. Info: WWW AIRTEL IN SI. The Available Credit Limit on your card is INR 5,88,926.58."
    private val iciciSi = "Transaction success notification for Standing Instructions on your ICICI Bank Credit Card. We have successfully processed your " +
        "payment of Rs 1064.21 towards Airtel Payments Bank Limited, with Standing Instruction ICfOwlMmTm, on 12 December 2026, through your ICICI Bank " +
        "Credit Card XX1234. Click here to manage your Standing Instructions."

    @Test fun standingInstructionNoticeAfterCardAlertIsOnePayment() = runBlocking {
        assertTrue(repo.ingestMessage(iciciAlert, "credit_cards@icicibank.com", t0, Sources.EMAIL, "email:<alert@icici>"))
        assertFalse(repo.ingestMessage(iciciSi, "credit_cards@icicibank.com", t0 + 35_000, Sources.EMAIL, "email:<si@icici>"))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun cardAlertAfterStandingInstructionNoticeIsOnePayment() = runBlocking {
        assertTrue(repo.ingestMessage(iciciSi, "credit_cards@icicibank.com", t0, Sources.EMAIL, "email:<si@icici>"))
        assertFalse(repo.ingestMessage(iciciAlert, "credit_cards@icicibank.com", t0 + 35_000, Sources.EMAIL, "email:<alert@icici>"))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun standingInstructionNoticesAloneAreEachAPayment() = runBlocking {
        // With no card alert, the notice is the only record; two of them are two payments.
        assertTrue(repo.ingestMessage(iciciSi, "credit_cards@icicibank.com", t0, Sources.EMAIL, "email:<si1@icici>"))
        val second = iciciSi.replace("ICfOwlMmTm", "Xq98a2gomo").replace("Airtel Payments Bank Limited", "Another Biller")
        assertTrue(repo.ingestMessage(second, "credit_cards@icicibank.com", t0 + 60_000, Sources.EMAIL, "email:<si2@icici>"))
        assertEquals(2, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun storedStandingInstructionPairIsMergedKeepingUserChoice() = runBlocking {
        assertTrue(repo.ingestMessage(iciciAlert, "credit_cards@icicibank.com", t0, Sources.EMAIL, "email:<alert@icici>"))
        val dao = db.txnDao()
        val alert = dao.getBySource(Sources.EMAIL).single()
        // Stored twice by an earlier build; the user then chose a category on the notice's copy.
        dao.insert(
            alert.copy(
                id = 0, sourceKey = "email:<si@icici>", rawText = iciciSi, timestamp = t0 + 35_000,
                merchant = "Airtel Payments Bank Limited", category = "Business", userSet = true,
            ),
        )
        assertEquals(1, repo.mergeDuplicateEmailTransactions())
        val left = dao.getBySource(Sources.EMAIL).single()
        assertEquals("email:<si@icici>", left.sourceKey)
        assertEquals("Business", left.category)
        assertTrue(repo.messageAlreadyImported("email:<alert@icici>", ignoreRead = true))
    }
}
