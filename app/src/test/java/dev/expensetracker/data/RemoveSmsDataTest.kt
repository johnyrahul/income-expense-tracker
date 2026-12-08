package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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

/** Removing SMS data keeps the payments Gmail also reported, and the user's changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoveSmsDataTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val t0 = 1_796_000_000_000L

    private val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345611 Not You? Call 18002586161"
    private val toPerson = "Sent Rs.75.00 From HDFC Bank A/C *1234 To RAMESH KUMAR On 02/12/26 Ref 433812345622 Not You? Call 18002586161"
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

    @Test fun smsTransactionsBecomeTheirEmailOrGo() = runBlocking {
        val dao = db.txnDao()
        // Seen by SMS and Gmail; the user set its category.
        assertTrue(repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.SMS, "sms:a"))
        assertFalse(repo.ingestMessage(swiggy, "alerts@hdfcbank.net", t0 + 60_000, Sources.EMAIL, "email:<s@hdfc>"))
        val swiggySms = dao.getBySource(Sources.SMS).single()
        repo.setCategory(swiggySms.id, "Gifts & Donations", rememberForMerchant = false)
        // Only in SMS.
        assertTrue(repo.ingestMessage(toPerson, "AD-HDFCBK", t0 + 86_400_000L, Sources.SMS, "sms:b"))
        // Only in Gmail.
        assertTrue(repo.ingestMessage(amazon, "alerts@hdfcbank.net", t0, Sources.EMAIL, "email:<a@hdfc>"))
        // A manual entry.
        repo.addManual(5000, false, "Groceries", "Corner shop", "", null, t0)

        assertEquals(1, repo.removeSmsData())

        assertEquals(0, dao.getBySource(Sources.SMS).size)
        val emails = dao.getBySource(Sources.EMAIL)
        assertEquals(2, emails.size)
        val kept = emails.single { it.sourceKey == "email:<s@hdfc>" }
        assertEquals(swiggySms.id, kept.id)
        assertEquals("Gifts & Donations", kept.category)
        assertTrue(kept.userSet)
        assertEquals(swiggy, kept.rawText)
        assertTrue(repo.messageAlreadyImported("email:<s@hdfc>"))
        assertEquals(1, dao.getBySource(Sources.MANUAL).size)
        // Running it again changes nothing.
        assertEquals(0, repo.removeSmsData())
    }

    @Test fun editOfAnSmsOnlyRowMovesToItsSeparateEmailTwin() = runBlocking {
        val dao = db.txnDao()
        assertTrue(repo.ingestMessage(amazon, "AD-HDFCBK", t0, Sources.SMS, "sms:c"))
        val sms = dao.getBySource(Sources.SMS).single()
        repo.setCategory(sms.id, "Shopping", rememberForMerchant = false)
        // An older build stored the email separately, 4 hours later.
        dao.insert(sms.copy(id = 0, source = Sources.EMAIL, sourceKey = "email:<late@hdfc>", timestamp = t0 + 4 * 3_600_000L, category = "Other", userSet = false))

        assertEquals(1, repo.removeSmsData())
        val email = dao.getBySource(Sources.EMAIL).single()
        assertEquals("Shopping", email.category)
        assertTrue(email.userSet)
    }
}
