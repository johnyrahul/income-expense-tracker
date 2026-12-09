package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import java.util.concurrent.Executors

/**
 * Updates re-run the repair and re-read the SMS inbox. Whatever the user changed must survive:
 * chosen categories, deleted transactions, account names/flags/ownership and manual entries.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeepsUserChangesTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_796_000_000_000L

    private val toPerson = "Sent Rs.400.00 From HDFC Bank A/C *1234 To RAMESH KUMAR On 03/12/26 Ref 433812345601 Not You? Call 18002586161"
    private val swiggy = "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345602 Not You? Call 18002586161"
    private val salary = "Dear Customer, Your A/c XX1234 is credited with INR 85,000.00 on 01-12-2026 by NEFT from ACME TECHNOLOGIES SALARY. Avl Bal INR 1,20,345.50"

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun importAll() {
        repo.ingestMessage(toPerson, "AD-HDFCBK", t0, Sources.EMAIL, "email:<hdfc-a>")
        repo.ingestMessage(swiggy, "AD-HDFCBK", t0 + day, Sources.EMAIL, "email:<hdfc-b>")
        repo.ingestMessage(salary, "AD-HDFCBK", t0 + 2 * day, Sources.EMAIL, "email:<hdfc-c>")
    }

    @Test fun repairAndRescanKeepUserChanges() = runBlocking {
        importAll()
        val txns = db.txnDao()
        val emails = txns.getBySource(Sources.EMAIL)
        assertEquals(3, emails.size)
        val person = emails.single { it.sourceKey == "email:<hdfc-a>" }
        val food = emails.single { it.sourceKey == "email:<hdfc-b>" }

        // The user answers a review, deletes a transaction, edits the account and adds cash.
        repo.setCategory(person.id, "Gifts & Donations", rememberForMerchant = false)
        repo.delete(food.id)
        val account = db.accountDao().getAll().single { it.last4 == "1234" }
        repo.renameAccount(account, "Salary account")
        repo.setSavings(db.accountDao().get(account.id)!!, true)
        repo.setOwnership(db.accountDao().get(account.id)!!, Ownership.MINE)
        repo.addManual(5000, false, "Groceries", "Corner shop", "", null, t0)
        repo.setBudget("Fuel", 600000, null)

        // An update: repair, then the whole inbox is read again.
        repo.repairEmailTransactions()
        importAll()

        val after = txns.getBySource(Sources.EMAIL)
        val personAfter = after.single { it.sourceKey == "email:<hdfc-a>" }
        assertEquals("Gifts & Donations", personAfter.category)
        assertFalse(personAfter.needsReview)
        assertTrue(personAfter.userSet)
        assertNull("deleted transaction came back", after.firstOrNull { it.sourceKey == "email:<hdfc-b>" })
        assertEquals(2, after.size)

        val accountAfter = db.accountDao().get(account.id)!!
        assertEquals("Salary account", accountAfter.name)
        assertTrue(accountAfter.isSavings)
        assertEquals(Ownership.MINE, accountAfter.ownership)
        assertEquals(personAfter.accountId, account.id)

        val budgets = db.budgetDao().observeAll().first()
        assertEquals(listOf(Budget("", "Fuel", 600000)), budgets)

        val manual = txns.getBySource(Sources.MANUAL)
        assertEquals(1, manual.size)
        assertEquals("Groceries", manual.single().category)
    }

    /** A bill the user marked paid, or whose amount they entered, stays so when its email is read again. */
    @Test fun cardBillMarksAreKept() = runBlocking {
        val t0 = 1_796_000_000_000L
        val statement = "Axis Bank Credit Card Statement for card no. XX9012. Please find attached your e-statement."
        assertTrue(repo.ingestStatement(statement, "cc.statements@axisbank.com", t0, "email:<st-1>"))
        val s = db.statementDao().getAll().single()
        repo.setStatementPaid(s.id, true)
        repo.setStatementTotal(s.id, 12_000_00)
        // The same email again (a rescan), and the same statement from a second Gmail account.
        assertTrue(repo.ingestStatement(statement, "cc.statements@axisbank.com", t0, "email:<st-1>"))
        assertTrue(repo.ingestStatement(statement + " Total Amount Due: Rs. 11,000.00", "cc.statements@axisbank.com", t0 + 60_000, "email:<st-2>"))
        repo.repairEmailTransactions()
        val after = db.statementDao().getAll().single()
        assertTrue(after.userPaid)
        assertEquals(12_000_00L, after.userTotalPaise)
        assertEquals(12_000_00L, after.total)
        assertEquals(11_000_00L, after.totalDuePaise)
    }

    @Test fun renamedPayeeSurvivesRepair() = runBlocking {
        importAll()
        val txns = db.txnDao()
        val person = txns.getBySource(Sources.EMAIL).single { it.sourceKey == "email:<hdfc-a>" }
        repo.renameMerchant(person, "Ramesh (plumber)")
        repo.repairEmailTransactions()
        assertEquals("Ramesh (plumber)", txns.getBySourceKey("email:<hdfc-a>")!!.merchant)
    }

    @Test fun repairFixesAWronglyReadPayeeButKeepsTheUsersCategory() = runBlocking {
        importAll()
        val txns = db.txnDao()
        val food = txns.getBySource(Sources.EMAIL).single { it.sourceKey == "email:<hdfc-b>" }
        repo.setCategory(food.id, "Shopping", false)
        txns.update(txns.getBySourceKey("email:<hdfc-b>")!!.copy(merchant = "support you in every step of the way"))
        repo.repairEmailTransactions()
        val after = txns.getBySourceKey("email:<hdfc-b>")!!
        assertEquals("SWIGGY", after.merchant)
        assertEquals("Shopping", after.category)
    }

    @Test fun repairFixesAScapiaEmiPayeeButKeepsARenamedOne() = runBlocking {
        val scapia = "Your transaction was successful. Your payment on 28-11-2026 at 02:11 PM using your Scapia Federal RuPay Credit " +
            "Card ending in 1234 has been successfully processed. Amount ₹2,618.00 Merchant Ponnusamy Biriyani Kalavasal Junction " +
            "Road Sa02 What's more? You can convert this spend into an EMI in just 3 easy steps! Convert to EMI Not you?"
        val scapia2 = scapia.replace("2,618.00", "1,200.00").replace("Ponnusamy Biriyani", "Velu Textiles")
        repo.ingestMessage(scapia, "scapiacards@federalbank.co.in", t0, Sources.EMAIL, "email:<scapia-a>")
        repo.ingestMessage(scapia2, "scapiacards@federalbank.co.in", t0 + 60_000, Sources.EMAIL, "email:<scapia-b>")
        val txns = db.txnDao()
        // What an older build stored: the payee read from "Convert to EMI".
        txns.update(txns.getBySourceKey("email:<scapia-a>")!!.copy(merchant = "EMI"))
        repo.renameMerchant(txns.getBySourceKey("email:<scapia-b>")!!, "Saree shop")
        repo.repairEmailTransactions()
        assertEquals("Ponnusamy Biriyani Kalavasal Junction Road Sa02", txns.getBySourceKey("email:<scapia-a>")!!.merchant)
        assertEquals("Saree shop", txns.getBySourceKey("email:<scapia-b>")!!.merchant)
    }

    @Test fun repairDropsASpendOfferButKeepsOneTheUserConfirmed() = runBlocking {
        val offer = "Spend and unlock bonus YES Rewardz with YES BANK Credit Card. To view this message in HTML format, click here " +
            "Enjoy bonus 4000 YES Rewardz on spending minimum of INR 82000 using your YES BANK Credit Card 1234."
        val txns = db.txnDao()
        // What an older build stored for two such offers.
        for (key in listOf("email:<offer-a>", "email:<offer-b>")) {
            txns.insert(Txn(amountPaise = 82_000_00, isIncome = false, timestamp = t0, merchant = "view this message in HTML format",
                category = "Other", needsReview = true, accountId = null, mode = "CARD", source = Sources.EMAIL,
                sourceKey = key, rawText = offer))
        }
        repo.setCategory(txns.getBySourceKey("email:<offer-b>")!!.id, "Shopping", rememberForMerchant = false)
        repo.repairEmailTransactions()
        assertNull("offer stayed a transaction", txns.getBySourceKey("email:<offer-a>"))
        assertEquals("Shopping", txns.getBySourceKey("email:<offer-b>")!!.category)
    }

    private val growwSip = "SIP: Units allocated. Hello Test User, It’s done! Mutual fund units have been allocated to your portfolio. " +
        "SCHEME NAME PGIM INDIA MIDCAP OPPORTUNITIES FUND - DIRECT PLAN - GROWTH SIP AMOUNT ₹4,999.75 UNITS ALLOCATED 63.248 ORDER ID GME0001TESTA"
    private val growwSip2 = growwSip.replace("PGIM INDIA MIDCAP OPPORTUNITIES FUND", "MAHINDRA MANULIFE FLEXI CAP YOJANA").replace("TESTA", "TESTB")

    @Test fun mergingAnOrderStoredTwiceKeepsTheUsersCopy() = runBlocking {
        val order = "Order Sent to AMC. ₹5,000 Order Sent to AMC Hi Test User, Your below investment has been successfully placed with " +
            "the AMC. HDFC Small Cap Fund Direct-Growth SIP Transaction ID: P-MF-HDFC-C-55"
        val done = "Your Investments are successful. ₹5,000 Investment Successful Hi Test User, Your investment request has been " +
            "successfully processed. HDFC Small Cap Fund Direct-Growth SIP Transaction ID: P-MF-HDFC-C-55"
        val txns = db.txnDao()
        repo.ingestMessage(order, "alerts@paytmmoney.com", t0, Sources.EMAIL, "email:<ptm-o>")
        // An earlier build stored the second email as another purchase; the user edited that copy.
        txns.insert(Txn(amountPaise = 5_000_00, isIncome = false, timestamp = t0 + 86_400_000, merchant = "HDFC Small Cap Fund Direct - Growth",
            category = "Investments", needsReview = false, accountId = null, mode = "OTHER", source = Sources.EMAIL, sourceKey = "email:<ptm-s>",
            rawText = done))
        val edited = txns.getBySourceKey("email:<ptm-s>")!!
        repo.setCategory(edited.id, "Self Transfer", rememberForMerchant = false)
        repo.renameMerchant(txns.get(edited.id)!!, "Small cap SIP")
        repo.mergeDuplicatePlatformOrders()
        assertNull(txns.getBySourceKey("email:<ptm-o>"))
        val kept = txns.getBySourceKey("email:<ptm-s>")!!
        assertEquals("Self Transfer", kept.category)
        assertEquals("Small cap SIP", kept.merchant)
    }

    @Test fun theOrderEmailBecomingTheRecordKeepsTheUsersEdits() = runBlocking {
        val debit = "Debit transaction alert for Axis Bank A/c. Your A/c no. XX1234 has been debited with INR 5000.00 by ACH-DR-BD-BSE Limited-TXVN."
        val order = "Order Sent to AMC. ₹5,000 Order Sent to AMC Hi Test User, Your below investment has been successfully placed with " +
            "the AMC. HDFC Small Cap Fund Direct-Growth SIP Transaction ID: P-MF-HDFC-C-56"
        val txns = db.txnDao()
        repo.ingestMessage(debit, "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-u>")
        val d = txns.getBySourceKey("email:<axis-u>")!!
        // The user confirmed the category (userSet), renamed it and added a note.
        repo.setCategory(d.id, "Investments", rememberForMerchant = false)
        repo.renameMerchant(txns.get(d.id)!!, "My small cap SIP")
        txns.update(txns.get(d.id)!!.copy(note = "for Ammu"))
        repo.ingestMessage(order, "alerts@paytmmoney.com", t0 + 3_600_000, Sources.EMAIL, "email:<ptm-u>")
        val t = txns.get(d.id)!!
        assertEquals("email:<ptm-u>", t.sourceKey)
        assertTrue(t.userSet)
        assertEquals("Investments", t.category)
        assertEquals("My small cap SIP", t.merchant)
        assertEquals("for Ammu", t.note)
        assertEquals(t0, t.timestamp)
        // A deleted purchase stays deleted when its emails are read again.
        repo.delete(t.id)
        repo.ingestMessage(order, "alerts@paytmmoney.com", t0 + 3_600_000, Sources.EMAIL, "email:<ptm-u>", ignoreRead = true)
        repo.ingestMessage(debit, "alerts@axisbank.com", t0, Sources.EMAIL, "email:<axis-u>", ignoreRead = true)
        assertNull(txns.getBySourceKey("email:<ptm-u>"))
        assertNull(txns.getBySourceKey("email:<axis-u>"))
    }

    @Test fun userChangesToAnAllotmentAreKept() = runBlocking {
        repo.ingestMessage(growwSip, "noreply@groww.in", t0, Sources.EMAIL, "email:<groww-1>")
        repo.ingestMessage(growwSip2, "noreply@groww.in", t0 + 60_000, Sources.EMAIL, "email:<groww-2>")
        val txns = db.txnDao()
        val a = txns.getBySourceKey("email:<groww-1>")!!
        val b = txns.getBySourceKey("email:<groww-2>")!!
        repo.setCategory(a.id, "Self Transfer", rememberForMerchant = false)
        repo.renameMerchant(txns.get(a.id)!!, "Midcap SIP")
        repo.delete(b.id)
        // An update: repair, then the whole window is read again.
        repo.repairEmailTransactions()
        repo.ingestMessage(growwSip, "noreply@groww.in", t0, Sources.EMAIL, "email:<groww-1>")
        repo.ingestMessage(growwSip2, "noreply@groww.in", t0 + 60_000, Sources.EMAIL, "email:<groww-2>")
        val after = txns.getBySourceKey("email:<groww-1>")!!
        assertEquals("Self Transfer", after.category)
        assertEquals("Midcap SIP", after.merchant)
        assertNull("deleted allotment came back", txns.getBySourceKey("email:<groww-2>"))
    }

    @Test fun userChangesToBondPayoutsAreKept() = runBlocking {
        val payout = "Just Credited: Monthly Interest for Test Bond. Hey Test User, The Monthly Interest for your investment in Test Bond " +
            "has been credited to your Demat-linked bank account. Total amount credited: ₹825.6 Interest amount (Pre-TDS) ₹917.3"
        assertTrue(repo.ingestMessage(payout, "transactions@wintwealth.com", t0, Sources.EMAIL, "email:<wint-a>"))
        val txns = db.txnDao()
        val t = txns.getBySourceKey("email:<wint-a>")!!
        assertEquals("Interest", t.category)
        repo.setCategory(t.id, "Dividend", rememberForMerchant = false)
        repo.renameMerchant(txns.get(t.id)!!, "Bond coupon")
        repo.repairEmailTransactions()
        // The platform pass reads it again even though it was read before.
        repo.ingestMessage(payout, "transactions@wintwealth.com", t0, Sources.EMAIL, "email:<wint-a>", ignoreRead = true)
        val after = txns.getBySourceKey("email:<wint-a>")!!
        assertEquals("Dividend", after.category)
        assertEquals("Bond coupon", after.merchant)
        assertEquals(1, txns.getBySource(Sources.EMAIL).size)
        repo.delete(after.id)
        repo.ingestMessage(payout, "transactions@wintwealth.com", t0, Sources.EMAIL, "email:<wint-a>", ignoreRead = true)
        assertNull("deleted payout came back", txns.getBySourceKey("email:<wint-a>"))
    }

    private val holderAlert = "Your add-on made a transaction. Alex made a transaction on their add-on Bank Federal Credit Card on 2026-12-07 10:24:41 " +
        "Amount ₹320.00 Merchant Acme Stores You can view the complete transaction history anytime on the app."
    private val addOnAlert = "Your transaction was successful. Your payment on 07-12-2026 at 10:24 AM using your Bank Federal RuPay Credit Card ending in 4321 " +
        "has been successfully processed. Amount ₹320.00 Merchant Acme Stores Not you?"

    private suspend fun storedTwice(): Pair<Txn, Txn> {
        repo.ingestMessage(holderAlert, "cards@federalbank.co.in", t0, Sources.EMAIL, "email:<h@fed>")
        val first = db.txnDao().getBySourceKey("email:<h@fed>")!!
        val id = db.txnDao().insert(first.copy(id = 0, sourceKey = "email:<o@fed>", rawText = addOnAlert, timestamp = t0 + 5_000))
        return first to db.txnDao().get(id)!!
    }

    @Test fun mergingMailboxCopiesKeepsTheEditedOne() = runBlocking {
        val (first, second) = storedTwice()
        repo.setCategory(second.id, "Groceries", rememberForMerchant = false)
        repo.renameMerchant(first, "Corner shop")
        assertEquals(1, repo.mergeDuplicateEmailTransactions())
        val kept = db.txnDao().getBySource(Sources.EMAIL).single()
        assertEquals(second.id, kept.id)
        assertEquals("Groceries", kept.category)
        assertTrue(kept.userSet)
        assertEquals("Corner shop", kept.merchant)
    }

    @Test fun copiesEditedDifferentlyAreLeftForTheUser() = runBlocking {
        val (first, second) = storedTwice()
        repo.setCategory(first.id, "Groceries", rememberForMerchant = false)
        repo.setCategory(second.id, "Shopping", rememberForMerchant = false)
        assertEquals(0, repo.mergeDuplicateEmailTransactions())
        assertEquals(2, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun deletedCopyStaysDeletedAfterMerge() = runBlocking {
        val (first, second) = storedTwice()
        repo.delete(second.id)
        assertEquals(0, repo.mergeDuplicateEmailTransactions())
        assertEquals(first.id, db.txnDao().getBySource(Sources.EMAIL).single().id)
        assertFalse(repo.ingestMessage(addOnAlert, "cards@federalbank.co.in", t0 + 5_000, Sources.EMAIL, second.sourceKey, ignoreRead = true))
        assertEquals(1, db.txnDao().getBySource(Sources.EMAIL).size)
    }

    @Test fun cardDefaultCategoryAppliesButKeepsUserChoices() = runBlocking {
        fun spend(ref: String, at: String) = "Rs.1,499.00 spent on HDFC Bank Card x9876 at $at on 2026-12-0$ref:18:22:10. Avl Lmt: Rs.85,000.00. Not you? Call 18002586161"
        assertTrue(repo.ingestMessage(spend("2", "AMAZON PAY INDIA"), "alerts@hdfcbank.net", t0, Sources.EMAIL, "email:<card-1>"))
        assertTrue(repo.ingestMessage(spend("3", "SOME SHOP"), "alerts@hdfcbank.net", t0 + day, Sources.EMAIL, "email:<card-2>"))
        val txns = db.txnDao()
        val mine = txns.getBySourceKey("email:<card-1>")!!
        repo.setCategory(mine.id, "Shopping", rememberForMerchant = false)
        val card = db.accountDao().getAll().single { it.last4 == "9876" }

        repo.setDefaultCategory(card, "Fuel")
        assertEquals("Shopping", txns.getBySourceKey("email:<card-1>")!!.category)
        val other = txns.getBySourceKey("email:<card-2>")!!
        assertEquals("Fuel", other.category)
        assertFalse(other.needsReview)

        // A new spend gets it; an update's repair keeps it and the user's own choice.
        assertTrue(repo.ingestMessage(spend("4", "ANOTHER SHOP"), "alerts@hdfcbank.net", t0 + 2 * day, Sources.EMAIL, "email:<card-3>"))
        assertEquals("Fuel", txns.getBySourceKey("email:<card-3>")!!.category)
        repo.repairEmailTransactions()
        assertEquals("Shopping", txns.getBySourceKey("email:<card-1>")!!.category)
        assertEquals("Fuel", txns.getBySourceKey("email:<card-2>")!!.category)
        assertEquals("Fuel", txns.getBySourceKey("email:<card-3>")!!.category)
        assertEquals("Fuel", db.accountDao().get(card.id)!!.defaultCategory)
    }
}
