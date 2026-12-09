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

        fun bill(today: LocalDate) = runBlocking {
            CardBillBuilder.build(db.statementDao().getAll(), repo.getCardPayments(0), db.accountDao().getAll(), today).single()
        }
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

    @Test fun credPaymentConfirmationPaysTheCardsBill() = runBlocking {
        assertTrue(repo.ingestMessage("Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON on 2026-12-02. Avl Lmt: Rs.85,000.00", "alerts@hdfcbank.net", at(2), Sources.EMAIL, "email:<spend>"))
        val statement = "Your HDFC Bank Credit Card Statement for card ending 9876. Statement date 08-12-2026. " +
            "Total Amount Due: Rs. 1,499.00 Minimum Amount Due: Rs. 200.00 Payment Due Date: 28-12-2026"
        assertTrue(repo.ingestStatement(statement, "Emailstatements.cards@hdfcbank.net", at(8), "email:<st>"))
        val cred = "your credit card bill payment was successful. Test, here is your payment confirmation Your credit card payment was " +
            "successful in 4.9 seconds HDFC Bank •••• 9876 payment details amount paid ₹1,499.00 payment date Dec 15, 2026 credited to " +
            "card Dec 15, 2026 transaction summary Order ID: J2G4N2NVP0Q Payment Method: UPI UTR No.: FNTRRBDDHDE0S4FLAMQ9LX2LIPH63300900 " +
            "CRED PROTECT Active"
        assertTrue(repo.ingestMessage(cred, "CRED <protect@cred.club>", at(15), Sources.EMAIL, "email:<cred-paid>"))
        val card = db.accountDao().getAll().single { it.kind == AccountKinds.CREDIT_CARD }
        val payment = db.txnDao().getBySource(Sources.EMAIL).single { it.isIncome }
        assertEquals(card.id, payment.accountId)
        assertEquals(Categorizer.CARD_BILL, payment.category)
        val bill = CardBillBuilder.build(db.statementDao().getAll(), repo.getCardPayments(0), db.accountDao().getAll(), LocalDate.of(2026, 12, 20)).single()
        assertEquals(BillStatus.PAID, bill.status)
        // The card's own payment-received alert a day later is the same payment.
        assertFalse(
            repo.ingestMessage(
                "Payment received on your HDFC Bank Credit Card. We have received payment of Rs. 1,499.00 towards your credit card ending 9876 on 16-12-2026.",
                "alerts@hdfcbank.net", at(16), Sources.EMAIL, "email:<paid>",
            ),
        )
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).count { it.isIncome })
        // A repair keeps it.
        repo.repairEmailTransactions()
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).count { it.isIncome })
    }

    @Test fun credConfirmationQuotingTheBillIsAPaymentNotAStatement() = runBlocking {
        assertTrue(repo.ingestMessage("Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON on 2026-12-02. Avl Lmt: Rs.85,000.00", "alerts@hdfcbank.net", at(2), Sources.EMAIL, "email:<spend>"))
        val statement = "Your HDFC Bank Credit Card Statement for card ending 9876. Statement date 08-12-2026. " +
            "Total Amount Due: Rs. 1,499.00 Minimum Amount Due: Rs. 200.00 Payment Due Date: 28-12-2026"
        assertTrue(repo.ingestStatement(statement, "Emailstatements.cards@hdfcbank.net", at(8), "email:<st>"))
        // CRED's confirmation also quotes the latest statement.
        val cred = "your credit card bill payment was successful. Test, here is your payment confirmation Your credit card payment was " +
            "successful in 5.8 seconds HDFC Bank •••• 9876 payment details amount paid ₹1,499.00 payment date Dec 15, 2026 credited to " +
            "card Dec 15, 2026 transaction summary Order ID: D6GQ3JD95V5 Payment Method: UPI UTR No.: 6N8EHDAEPRG9TSMPZ1ZJAXHCQ1E63250148 " +
            "CRED PROTECT Active Your card is protected with CRED for timely reminders and hidden charge detection. latest statement " +
            "detected bill amount 8th December, 2026 1,499.00 CRED protect scanned your latest statement for this card."
        // As the Gmail sync does: a statement first, else a transaction.
        assertFalse(repo.ingestStatement(cred, "CRED <protect@cred.club>", at(15), "email:<cred-paid>"))
        assertTrue(repo.ingestMessage(cred, "CRED <protect@cred.club>", at(15), Sources.EMAIL, "email:<cred-paid>"))
        assertEquals(1, db.statementDao().getAll().size)
        val bill = CardBillBuilder.build(db.statementDao().getAll(), repo.getCardPayments(0), db.accountDao().getAll(), LocalDate.of(2026, 12, 20)).single()
        assertEquals(BillStatus.PAID, bill.status)
        // One stored as a statement by the last build is dropped by the statement repair.
        db.statementDao().insert(CardStatement(sourceKey = "email:<cred-old>", accountId = null, bank = "HDFC", last4 = "9876",
            statementDate = LocalDate.of(2026, 12, 8).toEpochDay(), dueDate = null, totalDuePaise = 1_499_00L, rawText = cred.replace("D6GQ3JD95V5", "X1")))
        repo.repairStatements()
        assertEquals(1, db.statementDao().getAll().size)
    }

    @Test fun credNewsletterIsNotABill() = runBlocking {
        val newsletter = "your credit utilization ratio decoded | the fine print, explained. you spend ₹45,000 on a card with a ₹1,00,000 " +
            "limit. your bill is still weeks away. your payment is not late. but one number has already changed: your credit utilisation " +
            "ratio. LET'S GET INTO the fine print what the ratio means. when you know that, the number on your statement starts saying " +
            "more than amount due."
        assertFalse(repo.ingestStatement(newsletter, "CRED <protect@cred.club>", at(1, 7), "email:<news>"))
        // One stored by an earlier build goes, unless the user marked it.
        db.statementDao().insert(CardStatement(sourceKey = "email:<news-old>", accountId = null, bank = "", last4 = "",
            statementDate = LocalDate.of(2026, 7, 1).toEpochDay(), dueDate = null, totalDuePaise = 45_000_00L, rawText = newsletter))
        repo.repairStatements()
        assertTrue(db.statementDao().getAll().isEmpty())
    }

    @Test fun credPaymentFromTheBankIsTheFallback() = runBlocking {
        val statement = "Your Scapia card bill is generated. Total due ₹ 3,210.50 Pay by 15 Jan 2027 to avoid late fees."
        assertTrue(repo.ingestStatement(statement, "no-reply@scapia.cards", at(20), "email:<scapia>"))
        repo.addManual(3_210_50, false, Categorizer.CARD_BILL, "CRED", "", null, at(28))
        val bill = CardBillBuilder.build(repo.getStatements(), repo.getCardPayments(0), repo.getAllAccounts(), LocalDate.of(2026, 12, 30)).single()
        assertEquals(BillStatus.PAID, bill.status)
        assertEquals(Instant.ofEpochMilli(at(20)).atZone(zone).toLocalDate(), bill.statementDate)
    }

    private val credIcici = "Important : New bill for your ICICI Bank card XXXX-3007 is here. Customer, your credit card bill for June has been " +
        "generated ICICI Bank •••• 3007 bill summary total amount due ₹26,984.61 minimum due ₹17,160.00 due date July 16, 2026 " +
        "bill generated on Jun 27, 2026 paying on CRED"
    private val kiwiIcici = "Your ICICI Bank Credit Card Bill is due on 16-07-2026. Pay your bill effortlessly on Kiwi. The bill for your " +
        "ICICI Bank Credit Card xxxx-3007 is here. Total amount due: ₹26984.61 Payment due date: 16-07-2026 1,575 HDFC Bank Pay now"

    @Test fun credAndKiwiRemindersForOneBillAreOneBill() = runBlocking {
        assertTrue(repo.ingestStatement(credIcici, "CRED <protect@cred.club>", at(28, 6), "email:<cred>"))
        assertTrue(repo.ingestStatement(kiwiIcici, "Kiwi <hello@gokiwi.in>", at(5, 7), "email:<kiwi>"))
        val s = db.statementDao().getAll().single()
        assertEquals("ICICI", s.bank)
        assertEquals("3007", s.last4)
        assertEquals(LocalDate.of(2026, 6, 27).toEpochDay(), s.statementDate)
        assertEquals(LocalDate.of(2026, 7, 16).toEpochDay(), s.dueDate)
    }

    @Test fun repairRereadsStoredStatementsAndMergesDuplicates() = runBlocking {
        // As an earlier build stored them: no card digits, Kiwi's taken as HDFC, dates from the email.
        val dao = db.statementDao()
        dao.insert(CardStatement(sourceKey = "email:<cred>", accountId = null, bank = "ICICI", last4 = "", statementDate = LocalDate.of(2026, 6, 28).toEpochDay(), dueDate = null, totalDuePaise = 2_698_461L, rawText = credIcici))
        dao.insert(CardStatement(sourceKey = "email:<kiwi>", accountId = null, bank = "HDFC", last4 = "", statementDate = LocalDate.of(2026, 7, 5).toEpochDay(), dueDate = null, totalDuePaise = 2_698_461L, rawText = kiwiIcici, userPaid = true))
        repo.repairStatements()
        val s = dao.getAll().single()
        assertEquals("ICICI", s.bank)
        assertEquals("3007", s.last4)
        assertEquals(LocalDate.of(2026, 6, 27).toEpochDay(), s.statementDate)
        assertEquals(LocalDate.of(2026, 7, 16).toEpochDay(), s.dueDate)
        assertTrue("a mark on either copy is kept", s.userPaid)
        assertTrue(repo.messageAlreadyImported("email:<kiwi>"))
    }

    @Test fun replacedCardsBillUnderBothNumbersIsOneBill() = runBlocking {
        fun cred(last4: String) = "Important : New bill for your Federal Bank card XXXX-$last4 is here. Customer, your credit card bill for " +
            "September has been generated Federal Bank •••• $last4 bill summary total amount due ₹35,531.07 minimum due ₹1,776.55 " +
            "due date October 13, 2026 bill generated on Sep 24, 2026 paying on CRED"
        assertTrue(repo.ingestStatement(cred("1959"), "CRED <protect@cred.club>", at(26, 9), "email:<old>"))
        assertTrue(repo.ingestStatement(cred("0811"), "CRED <protect@cred.club>", at(27, 9), "email:<new>"))
        assertEquals(1, db.statementDao().getAll().size)
    }

    @Test fun repairDropsRewardPointsStatements() = runBlocking {
        val dao = db.statementDao()
        dao.insert(CardStatement(sourceKey = "email:<pts>", accountId = null, bank = "SBI", last4 = "", statementDate = LocalDate.of(2026, 7, 26).toEpochDay(), dueDate = null, totalDuePaise = null,
            rawText = "E-statement: You have 140 Points worth Rs.35 as on 30, June 2026. Here is your Reward Point E-Statement for the month of Jun 2026."))
        repo.repairStatements()
        assertTrue(dao.getAll().isEmpty())
        assertTrue(repo.messageAlreadyImported("email:<pts>"))
    }
}
