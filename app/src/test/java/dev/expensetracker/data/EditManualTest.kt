package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** A manual (cash) entry can be edited after it was added; alert transactions can't be this way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EditManualTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val t0 = 1_796_000_000_000L

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    @Test fun manualEntryCanBeEdited() = runBlocking {
        repo.addManual(120_00, false, "Food & Dining", "Tea", "", null, t0)
        val added = db.txnDao().getBySource(Sources.MANUAL).single()
        repo.updateManual(added, 450_00, false, "Groceries", "Vegetables", "market", null, t0 + 3_600_000)
        val edited = db.txnDao().get(added.id)!!
        assertEquals(450_00L, edited.amountPaise)
        assertEquals("Groceries", edited.category)
        assertEquals("Vegetables", edited.merchant)
        assertEquals("market", edited.note)
        assertEquals(t0 + 3_600_000, edited.timestamp)
        assertEquals(added.accountId, edited.accountId)
        assertTrue(edited.userSet)
        assertEquals(1, db.txnDao().getBySource(Sources.MANUAL).size)
    }

    @Test fun alertTransactionsAreNotChangedByAManualEdit() = runBlocking {
        val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345611 Not You? Call 18002586161"
        assertTrue(repo.ingestMessage(swiggy, "alerts@hdfcbank.net", t0, Sources.EMAIL, "email:<a>"))
        val email = db.txnDao().getBySource(Sources.EMAIL).single()
        repo.updateManual(email, 1_00, true, "Salary", "x", "", null, t0)
        assertEquals(email, db.txnDao().get(email.id))
    }
}
