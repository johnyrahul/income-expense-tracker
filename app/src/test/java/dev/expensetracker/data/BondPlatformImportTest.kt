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

/** Wint Wealth purchases become Investments (once per purchase); payouts become interest income. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BondPlatformImportTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository
    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_796_000_000_000L
    private val mail = WintMail()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun all() = db.txnDao().getAllWithAccounts().map { it.txn }

    @Test fun sipPaymentAndSettlementAreOnePurchase() = runBlocking {
        assertTrue(repo.ingestMessage(mail.sipPaid, "transactions@wintwealth.com", t0, Sources.EMAIL, "email:<wint-1>"))
        assertFalse(repo.ingestMessage(mail.completed, "transactions@wintwealth.com", t0 + 2 * day, Sources.EMAIL, "email:<wint-2>"))
        val t = all().single()
        assertEquals("Investments", t.category)
        assertEquals("Test Finance", t.merchant)
        assertEquals(9_980_92L, t.amountPaise)
        assertFalse(t.isIncome)
        // A rescan that ignores the read flag doesn't add it again, and the repair leaves it alone.
        assertFalse(repo.ingestMessage(mail.completed, "transactions@wintwealth.com", t0 + 2 * day, Sources.EMAIL, "email:<wint-2>", ignoreRead = true))
        repo.repairEmailTransactions()
        assertEquals(1, all().size)
        assertEquals("Test Finance", all().single().merchant)
    }

    @Test fun payoutsAreInterestIncomeAndPrincipalBack() = runBlocking {
        assertTrue(repo.ingestMessage(mail.interest, "transactions@wintwealth.com", t0, Sources.EMAIL, "email:<wint-3>"))
        assertTrue(repo.ingestMessage(mail.amortised, "transactions@wintwealth.com", t0 + day, Sources.EMAIL, "email:<wint-4>"))
        val txns = all()
        assertEquals(3, txns.size)
        assertTrue(txns.all { it.isIncome })
        assertEquals(setOf(825_60L, 274_50L), txns.filter { it.category == "Interest" }.map { it.amountPaise }.toSet())
        assertEquals(5_541_20L, txns.single { it.category == "Investments" }.amountPaise)
        repo.repairEmailTransactions()
        assertEquals(3, all().size)
    }

    private class WintMail {
        val sipPaid = "Payment Successfull for SIP Instalment – ₹9980.92 in Test Finance ✅. Hey Test User, Your SIP instalment of ₹9980.92 " +
            "has been successfully invested in Test Finance. Here are your investment details: Bond Name: Test Finance Returns: 11% YTM " +
            "Amount Invested: ₹9980.92 Your investment continues to earn you an additional 0.25% on all SIP investments"

        val completed = "Investment Successful for Test Finance. Hey Test User, Congratulations! Your Investment in Test Finance has been " +
            "completed. The settlement process has been completed, and securities have been credited to your Wint Wealth Demat Account. " +
            "Order ID 1234567 PRODUCT NAME Test Finance ISIN INE000X00000 SECURITY NAME TEST FINANCE LIMITED 10.5 NCD COUPON RATE 10.5% " +
            "FACE VALUE PER UNIT ₹10000 NUMBER OF UNITS 1 CLEAN PRICE PER UNIT ₹10001.06 ACCRUED INTEREST PER UNIT ₹-20.137 " +
            "TOTAL PRINCIPAL AMOUNT ₹10000 TOTAL ACCRUED INTEREST/EX INTEREST ₹-20.14 TOTAL CONSIDERATION ₹9980.92 " +
            "STAMP DUTY (TO BE PAID BY BUYER) ₹0 TOTAL INVESTMENT AMOUNT (INCLUSIVE OF STAMP DUTY) ₹ 9980.92 BUYER SETTLEMENT DETAILS"

        val interest = "💸 Just Credited: Monthly Interest for Test Capital (Test Finserve). Hey Test User, The Monthly Interest for your " +
            "investment in Test Capital (Test Finserve) has been credited to your Demat-linked bank account. 👉🏻 Total amount credited: ₹825.6 " +
            "Here are all the details for your reference: Interest amount (Pre-TDS) ₹917.3 TDS deducted ₹91.7 ISIN INE000X00001 Date of payout 26-Oct-2026"

        val amortised = "💸 Just Credited: Amortised Principal and Interest for Test Pool. Hey Test User, Amortised Principal and Monthly Interest " +
            "for your investment in Test Pool has been credited to your Demat-linked bank account. 👉🏻 Total amount credited: ₹5815.7 " +
            "Here are all the details for your reference: Principal amount credited ₹5541.2 Interest amount (Pre-TDS) ₹305 TDS deducted ₹30.5 " +
            "ISIN INE000X00002 Interest amount credited ₹274.5 Date of payout 20-Nov-2026"
    }
}
