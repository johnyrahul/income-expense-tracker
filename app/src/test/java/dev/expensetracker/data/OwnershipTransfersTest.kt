package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.expensetracker.parser.Categorizer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Marking an account Mine or Not mine re-checks the transfers it was one side of, and nothing else:
 * money sent to a family member's account is no longer a self transfer once that account is marked
 * Not mine, and pairs again when it is marked Mine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OwnershipTransfersTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    private val t0 = 1_796_000_000_000L

    private val sent = "Sent Rs.4000.00 From HDFC Bank A/C *1234 To ACHAMA On 03/12/26 Ref 433812345601 Not You? Call 18002586161"
    private val received = "Dear Customer, Your A/c XX5678 is credited with INR 4,000.00 on 03-12-2026 by UPI from RAHUL. Avl Bal INR 20,345.50"
    private val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345602 Not You? Call 18002586161"

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun txn(key: String) = db.txnDao().getBySourceKey(key)!!
    private suspend fun account(last4: String) = db.accountDao().getAll().single { it.last4 == last4 }

    @Test fun markingAnAccountNotMineUndoesItsSelfTransfers() = runBlocking {
        repo.ingestMessage(sent, "AD-HDFCBK", t0, Sources.EMAIL, "email:<sent>")
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0 + 30_000, Sources.EMAIL, "email:<swiggy>")
        repo.ingestMessage(received, "AD-AXISBK", t0 + 60_000, Sources.EMAIL, "email:<received>")
        // Both accounts start unconfirmed, so the two sides pair as a self transfer.
        assertEquals(Categorizer.SELF_TRANSFER, txn("email:<sent>").category)
        assertEquals(Categorizer.SELF_TRANSFER, txn("email:<received>").category)
        val swiggyBefore = txn("email:<swiggy>")

        repo.setOwnership(account("5678"), Ownership.NOT_MINE)
        assertNotEquals(Categorizer.SELF_TRANSFER, txn("email:<sent>").category)
        assertEquals(swiggyBefore, txn("email:<swiggy>"))

        repo.setOwnership(account("5678"), Ownership.MINE)
        assertEquals(Categorizer.SELF_TRANSFER, txn("email:<sent>").category)
        assertEquals(Categorizer.SELF_TRANSFER, txn("email:<received>").category)
        assertEquals(swiggyBefore, txn("email:<swiggy>"))
    }

    @Test fun userChoicesSurviveOwnershipChanges() = runBlocking {
        repo.ingestMessage(sent, "AD-HDFCBK", t0, Sources.EMAIL, "email:<sent>")
        repo.ingestMessage(received, "AD-AXISBK", t0 + 60_000, Sources.EMAIL, "email:<received>")
        repo.setCategory(txn("email:<sent>").id, Categorizer.SELF_TRANSFER, rememberForMerchant = false)

        repo.setOwnership(account("5678"), Ownership.NOT_MINE)
        assertEquals(Categorizer.SELF_TRANSFER, txn("email:<sent>").category)
    }

    @Test fun confirmingAnAccountChangesNothingElse() = runBlocking {
        repo.ingestMessage(sent, "AD-HDFCBK", t0, Sources.EMAIL, "email:<sent>")
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0 + 30_000, Sources.EMAIL, "email:<swiggy>")
        repo.ingestMessage(received, "AD-AXISBK", t0 + 60_000, Sources.EMAIL, "email:<received>")
        val before = db.txnDao().getBySource(Sources.EMAIL).sortedBy { it.id }
        // Unconfirmed accounts already count as the user's, so confirming them must not move anything.
        repo.setOwnership(account("1234"), Ownership.MINE)
        repo.setOwnership(account("5678"), Ownership.MINE)
        assertEquals(before, db.txnDao().getBySource(Sources.EMAIL).sortedBy { it.id })
    }
}
