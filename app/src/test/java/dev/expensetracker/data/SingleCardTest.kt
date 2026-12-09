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
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/** Scapia is one card per person: whatever digits its emails show, they're all that one card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SingleCardTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val zone = ZoneId.systemDefault()
    private fun at(day: Int) = LocalDate.of(2026, 12, day).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
    private fun spend(last4: String, amount: String, merchant: String) =
        "Your transaction was successful. Your payment on 02-12-2026 at 02:11 PM using your Scapia Federal RuPay Credit Card " +
            "ending in $last4 has been successfully processed. Amount ₹$amount Merchant $merchant Not you? Head to Support on the Scapia app."

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun myScapia(): Account {
        db.accountDao().insert(Account(name = "Scapia", bank = "Federal", last4 = "", kind = AccountKinds.CREDIT_CARD, ownership = Ownership.MINE))
        return db.accountDao().find("Federal", "", AccountKinds.CREDIT_CARD)!!
    }

    @Test fun newAlertsWithAnyDigitsGoToTheOneCard() = runBlocking {
        val card = myScapia()
        assertTrue(repo.ingestMessage(spend("1959", "406.00", "Swiggy"), "scapiacards@federalbank.co.in", at(2), Sources.EMAIL, "email:<a>"))
        assertTrue(repo.ingestMessage(spend("0811", "150.00", "Nair Store"), "scapiacards@federalbank.co.in", at(3), Sources.EMAIL, "email:<b>"))
        val cards = db.accountDao().getAll().filter { it.kind == AccountKinds.CREDIT_CARD }
        assertEquals(listOf(card.id), cards.map { it.id })
        assertTrue(db.txnDao().getBySource(Sources.EMAIL).all { it.accountId == card.id })
    }

    @Test fun earlierNumberedEntriesMergeIntoTheCardKeepingEdits() = runBlocking {
        val card = myScapia()
        val accounts = db.accountDao()
        val txns = db.txnDao()
        // What an older build made: one card entry per set of digits.
        for ((i, last4) in listOf("1959", "0811").withIndex()) {
            accounts.insert(Account(name = "Federal Card ••$last4", bank = "Federal", last4 = last4, kind = AccountKinds.CREDIT_CARD))
            val id = accounts.find("Federal", last4, AccountKinds.CREDIT_CARD)!!.id
            txns.insert(
                Txn(amountPaise = 406_00L + i, isIncome = false, timestamp = at(2 + i), merchant = "Swiggy", category = "Food & Dining",
                    needsReview = false, accountId = id, mode = "CARD", source = Sources.EMAIL, sourceKey = "email:<old-$last4>",
                    rawText = spend(last4, "406.00", "Swiggy")),
            )
        }
        repo.setCategory(txns.getBySourceKey("email:<old-0811>")!!.id, "Groceries", rememberForMerchant = false)
        // A refund notice on the same digits that doesn't say "Scapia" goes with its card.
        val on0811 = accounts.find("Federal", "0811", AccountKinds.CREDIT_CARD)!!.id
        txns.insert(
            Txn(amountPaise = 120_00, isIncome = true, timestamp = at(5), merchant = "Swiggy", category = "Refund",
                needsReview = false, accountId = on0811, mode = "CARD", source = Sources.EMAIL, sourceKey = "email:<refund>",
                rawText = "Refund of ₹120.00 credited to your Federal Bank Credit Card ending 0811."),
        )

        assertEquals(2, repo.mergeSingleCardAccounts())

        val cards = accounts.getAll().filter { it.kind == AccountKinds.CREDIT_CARD }
        assertEquals(listOf(card), cards)
        assertTrue(txns.getBySource(Sources.EMAIL).all { it.accountId == card.id })
        assertEquals("Groceries", txns.getBySourceKey("email:<old-0811>")!!.category)
        // Later alerts with those digits land on the card too.
        assertTrue(repo.ingestMessage(spend("1959", "99.00", "Cafe"), "scapiacards@federalbank.co.in", at(9), Sources.EMAIL, "email:<new>"))
        assertEquals(card.id, txns.getBySourceKey("email:<new>")!!.accountId)
        // An email repair keeps them there.
        repo.repairEmailTransactions()
        assertTrue(txns.getBySource(Sources.EMAIL).all { it.accountId == card.id })
    }

    @Test fun numberedEntriesBecomeTheCardWhenThereIsNoneYet() = runBlocking {
        val accounts = db.accountDao()
        accounts.insert(Account(name = "My Scapia", bank = "Federal", last4 = "9487", kind = AccountKinds.CREDIT_CARD, ownership = Ownership.MINE))
        val id = accounts.find("Federal", "9487", AccountKinds.CREDIT_CARD)!!.id
        db.txnDao().insert(
            Txn(amountPaise = 50_00, isIncome = false, timestamp = at(4), merchant = "Cafe", category = "Food & Dining",
                needsReview = false, accountId = id, mode = "CARD", source = Sources.EMAIL, sourceKey = "email:<x>",
                rawText = spend("9487", "50.00", "Cafe")),
        )
        assertEquals(1, repo.mergeSingleCardAccounts())
        val card = accounts.getAll().single { it.kind == AccountKinds.CREDIT_CARD }
        assertEquals("", card.last4)
        assertEquals("My Scapia", card.name)
        assertEquals(Ownership.MINE, card.ownership)
    }
}
