package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Gmail alerts imported by an older parser are re-read once: offers are dropped, directions and
 * merchants corrected. Whatever the user set is never touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EmailRepairTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val t0 = 1_796_000_000_000L

    private val loanOffer = "Credit Card xx1234: Loan Facility Reminder. Rs. 294000 loan option available ------ To view this message in HTML format, click here"
    private val cardSpend = "A payment was made using your Credit Card. HDFC BANK --> Dear Customer, Greetings from HDFC Bank. We would like to inform you that " +
        "Rs. 151.00 has been debited from your HDFC Bank Credit Card ending 1234 towards Flipkart on 11 Oct, 2026 at 09:48:32 . To check your available balance"
    private val netflix = "Transaction Success notification for Standing Instruction on your ICICI Bank Credit Card. ICICI Bank Online Dear Customer, We have " +
        "successfully processed your payment of INR 199.00 towards NETFLIX, with Standing Instruction Xq98a2gomo, on 18/08/2026, through your ICICI Bank " +
        "Credit Card 5678. If you have erroneously received this message, please delete it."

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    /** A row as an older parser stored it. */
    private suspend fun stale(key: String, text: String, isIncome: Boolean, merchant: String, category: String, amount: Long, userSet: Boolean = false) =
        db.txnDao().insert(
            Txn(
                amountPaise = amount, isIncome = isIncome, timestamp = t0, merchant = merchant, category = category,
                needsReview = !userSet, accountId = null, mode = "OTHER", source = Sources.EMAIL, sourceKey = key,
                rawText = text, userSet = userSet,
            ),
        )

    @Test fun repairFixesOldImportsAndKeepsUserChoices() = runBlocking {
        val offer = stale("email:a", loanOffer, isIncome = true, merchant = "", category = "Interest", amount = 29400000)
        val spend = stale("email:b", cardSpend, isIncome = false, merchant = "inform you that Rs", category = "Other", amount = 15100)
        val si = stale("email:c", netflix, isIncome = true, merchant = "", category = "Other", amount = 19900)
        // The user already looked at this one and chose a category: it stays exactly as it is.
        val mine = stale("email:d", loanOffer, isIncome = true, merchant = "", category = "Business", amount = 29400000, userSet = true)

        repo.repairEmailTransactions()

        val txns = db.txnDao()
        assertNull(txns.get(offer))
        txns.get(spend)!!.let {
            assertEquals("Flipkart", it.merchant)
            assertEquals("Shopping", it.category)
            assertFalse(it.isIncome)
        }
        txns.get(si)!!.let {
            assertFalse(it.isIncome)
            assertEquals("NETFLIX", it.merchant)
            assertEquals("Entertainment", it.category)
        }
        txns.get(mine)!!.let {
            assertEquals("Business", it.category)
            assertTrue(it.isIncome)
            assertTrue(it.userSet)
        }

        // Running it again changes nothing.
        assertEquals(0, repo.repairEmailTransactions())
    }
}
