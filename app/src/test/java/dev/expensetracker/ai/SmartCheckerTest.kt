package dev.expensetracker.ai

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.expensetracker.data.AppDatabase
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import kotlinx.coroutines.flow.first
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
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.Executors

/** The AI only suggests: a likely offer is held out of totals until the user answers; nothing else changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartCheckerTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private lateinit var settings: Settings
    private var answer: String? = "VERDICT: OFFER\nCATEGORY: Other\nREASON: A loan offer, no money moved."
    private var asked = 0
    private lateinit var checker: SmartChecker

    private val t0 = 1_796_000_000_000L
    private val month = YearMonth.from(Instant.ofEpochMilli(t0).atZone(ZoneId.systemDefault()))
    private val credit = "Dear Customer, Your A/c XX1234 is credited with INR 85,000.00 on 01-12-2026 by NEFT from ACME TECHNOLOGIES SALARY. Avl Bal INR 1,20,345.50"
    private val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345602 Not You? Call 18002586161"

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
        settings = Settings(context)
        settings.aiFirstTxnId = -1
        settings.smartSuggestionsEnabled = true
        checker = SmartChecker(repo, settings, ask = { asked++; answer })
    }

    @After fun tearDown() = db.close()

    private val pitch = "Congratulations! You are eligible for a pre-approved personal loan. Get Rs 85,000 in your account instantly. Apply now."

    /** An email the AI should hold: inserted directly so the test doesn't depend on the parser accepting it. */
    private suspend fun insertEmail(raw: String, key: String, paise: Long = 85_000_00, income: Boolean = true) =
        db.txnDao().insert(
            dev.expensetracker.data.Txn(
                amountPaise = paise, isIncome = income, timestamp = t0, merchant = "X", category = "Other",
                needsReview = false, accountId = null, mode = "NEFT", source = Sources.EMAIL, sourceKey = key, rawText = raw,
            ),
        )

    private suspend fun ids() = repo.month(month).first().map { it.txn.id }

    @Test fun onlyNewTransactionsAreChecked() = runBlocking {
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.EMAIL, "email:<old>")
        assertEquals(0, checker.checkNew()) // first run: sets the starting point only
        assertEquals(0, checker.checkNew())
        assertEquals(0, asked)
    }

    @Test fun likelyOfferIsHeldUntilTheUserAnswers() = runBlocking {
        checker.checkNew()
        val id = insertEmail(pitch, "email:<pitch>")
        val before = db.txnDao().get(id)!!
        assertEquals(1, checker.checkNew())
        // Held: out of the totals, waiting in review. The transaction itself is unchanged.
        assertFalse(id in ids())
        assertEquals(listOf(id), repo.heldIn(month).first().map { it.txn.id })
        assertEquals(before, db.txnDao().get(id))
        // "It's real" counts it again, and it isn't asked about again.
        repo.keepAsReal(id)
        assertTrue(id in ids())
        assertTrue(repo.heldIn(month).first().isEmpty())
        assertEquals(0, checker.checkNew())
    }

    @Test fun notATransactionIsDeletedAndNeverReimported() = runBlocking {
        checker.checkNew()
        repo.ingestMessage(credit, "AD-HDFCBK", t0, Sources.EMAIL, "email:<credit>")
        val id = db.txnDao().getBySource(Sources.EMAIL).single().id
        checker.askAbout(id)
        repo.delete(id)
        assertNull(db.aiCheckDao().get(id))
        assertFalse(repo.ingestMessage(credit, "AD-HDFCBK", t0, Sources.EMAIL, "email:<credit>"))
    }

    @Test fun smallSpendsAreNotSentAndNothingRunsWhenTheModelCant() = runBlocking {
        checker.checkNew()
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.EMAIL, "email:<swiggy>")
        val t = db.txnDao().getBySource(Sources.EMAIL).single()
        checker.checkNew()
        if (!t.needsReview) assertEquals(0, asked)
        answer = null
        repo.ingestMessage(credit, "AD-HDFCBK", t0, Sources.EMAIL, "email:<credit>")
        assertEquals(0, checker.checkNew())
        // Not recorded, so it is tried again next time.
        val creditId = db.txnDao().getBySource(Sources.EMAIL).single { it.isIncome }.id
        assertNull(db.aiCheckDao().get(creditId))
    }

    @Test fun askAiNeverHoldsOrChangesAnything() = runBlocking {
        repo.ingestMessage(credit, "AD-HDFCBK", t0, Sources.EMAIL, "email:<credit>")
        val t = db.txnDao().getBySource(Sources.EMAIL).single()
        val check = checker.askAbout(t.id)!!
        assertFalse(check.held)
        assertTrue(t.id in ids())
        assertEquals(t, db.txnDao().get(t.id))
    }

    @Test fun offIsOff() = runBlocking {
        settings.smartSuggestionsEnabled = false
        checker.checkNew()
        repo.ingestMessage(credit, "AD-HDFCBK", t0, Sources.EMAIL, "email:<credit>")
        assertEquals(0, checker.checkNew())
        assertEquals(0, asked)
    }

    @Test fun acceptingASuggestionRemembersItForThePayee() = runBlocking {
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0, Sources.EMAIL, "email:<swiggy-1>")
        val first = db.txnDao().getBySource(Sources.EMAIL).single()
        repo.acceptAiCategory(first.id, "Shopping")
        assertEquals("Shopping", db.txnDao().get(first.id)!!.category)
        // A later payment to the same payee gets it on import.
        repo.ingestMessage(swiggy.replace("433812345602", "433812345699"), "AD-HDFCBK", t0 + 1000, Sources.EMAIL, "email:<swiggy-2>")
        val second = db.txnDao().getBySource(Sources.EMAIL).single { it.id != first.id }
        assertEquals("Shopping", second.category)
        assertFalse(second.needsReview)
    }

    @Test fun aRealCreditIsNotHeldEvenIfTheModelSaysOffer() = runBlocking {
        checker.checkNew()
        // A friend paying back by UPI (anonymised): the model called it a pitch because the sender is a person.
        val id = insertEmail(
            "You have received a credit in your account. Dear Customer, Rs.1000.00 has been credited to your account **1234 " +
                "by VPA friend42@okaxis A FRIEND on 12-12-26. Your UPI transaction reference number is 634512345678.",
            "email:<repayment>", paise = 1_000_00,
        )
        answer = "VERDICT: OFFER\nCATEGORY: Other\nREASON: The sender is an external entity, suggesting a pitch."
        assertEquals(1, checker.checkNew())
        assertTrue(id in ids())
        assertFalse(db.aiCheckDao().get(id)!!.held)
    }

    @Test fun choosingACategoryReleasesAHeldItem() = runBlocking {
        checker.checkNew()
        val id = insertEmail(pitch, "email:<pitch>")
        checker.checkNew()
        assertTrue(db.aiCheckDao().get(id)!!.held)
        repo.setCategory(id, "Other", rememberForMerchant = false)
        assertTrue(id in ids())
        assertFalse(db.aiCheckDao().get(id)!!.held)
    }
}
