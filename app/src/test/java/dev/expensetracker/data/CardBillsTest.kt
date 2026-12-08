package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.expensetracker.parser.BillStatus
import dev.expensetracker.parser.Categorizer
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/** Statement emails become bills (not transactions), and payments after them mark them paid. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardBillsTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val zone = ZoneId.systemDefault()
    private fun at(day: Int, month: Int = 12) = LocalDate.of(2026, month, day).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    @Test fun statementIsABillNotATransaction() = runBlocking {
        // The card exists from a spend alert.
        assertTrue(repo.ingestMessage("Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON on 2026-12-02. Avl Lmt: Rs.85,000.00", "alerts@hdfcbank.net", at(2), Sources.EMAIL, "email:<spend>"))
        val statement = "Your HDFC Bank Credit Card Statement for card ending 9876. Statement date 08-12-2026. " +
            "Total Amount Due: Rs. 1,499.00 Minimum Amount Due: Rs. 200.00 Payment Due Date: 28-12-2026"
        assertTrue(repo.ingestStatement(statement, "Emailstatements.cards@hdfcbank.net", at(8), "email:<st>"))
        assertFalse(repo.ingestMessage(statement, "Emailstatements.cards@hdfcbank.net", at(8), Sources.EMAIL, "email:<st>"))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)
        val s = db.statementDao().getAll().single()
        val card = db.accountDao().getAll().single { it.kind == AccountKinds.CREDIT_CARD }
        assertEquals(card.id, s.accountId)
        assertEquals(1_499_00L, s.totalDuePaise)

        fun bill(today: LocalDate) = CardBillBuilder.build(
            db.statementDao().getAll(),
            runBlocking { repo.getCardPayments(0) },
            db.accountDao().getAll(),
            today,
        ).single()
        assertEquals(BillStatus.UNPAID, bill(LocalDate.of(2026, 12, 10)).status)
        assertEquals(BillStatus.OVERDUE, bill(LocalDate.of(2026, 12, 29)).status)

        // The card's payment-received email pays it.
        assertTrue(
            repo.ingestMessage(
                "Payment received on your HDFC Bank Credit Card. We have received payment of Rs. 1,499.00 towards your credit card ending 9876 on 20-12-2026.",
                "alerts@hdfcbank.net", at(20), Sources.EMAIL, "email:<paid>",
            ),
        )
        val payment = db.txnDao().getBySource(Sources.EMAIL).first { it.isIncome }
        assertEquals(Categorizer.CARD_BILL, payment.category)
        val paid = bill(LocalDate.of(2026, 12, 29))
        assertEquals(BillStatus.PAID, paid.status)
        assertEquals(listOf(payment.id), paid.payments.map { it.txn.id })
    }

    @Test fun credPaymentFromTheBankIsTheFallback() = runBlocking {
        val statement = "Your Scapia card bill is generated. Total due ₹ 3,210.50 Pay by 15 Jan 2027 to avoid late fees."
        assertTrue(repo.ingestStatement(statement, "no-reply@scapia.cards", at(20), "email:<scapia>"))
        repo.addManual(3_210_50, false, Categorizer.CARD_BILL, "CRED", "", null, at(28))
        val bill = CardBillBuilder.build(repo.getStatements(), repo.getCardPayments(0), repo.getAllAccounts(), LocalDate.of(2026, 12, 30)).single()
        assertEquals(BillStatus.PAID, bill.status)
        assertEquals(Instant.ofEpochMilli(at(20)).atZone(zone).toLocalDate(), bill.statementDate)
    }
}
