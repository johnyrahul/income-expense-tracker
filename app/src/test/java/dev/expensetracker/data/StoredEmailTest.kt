package dev.expensetracker.data

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Emails read are kept with their text, so the one-time passes after a parser fix read them
 * from the phone instead of downloading them again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StoredEmailTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TransactionRepository

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setTransactionExecutor(Executors.newSingleThreadExecutor())
            .build()
        repo = TransactionRepository(db)
    }

    @After fun tearDown() = db.close()

    @Test fun emailReadIsKeptWithItsText() = runBlocking {
        repo.saveEmailRead("email:<a@bank>", "Debit alert", "alerts@bank.in", 1234L, "Rs 250 debited")
        val e = repo.storedEmail("email:<a@bank>")!!
        assertEquals("Debit alert", e.subject)
        assertEquals("alerts@bank.in", e.sender)
        assertEquals(1234L, e.receivedAt)
        assertEquals("Rs 250 debited", e.body)
        assertTrue(repo.messageAlreadyImported("email:<a@bank>"))
    }

    @Test fun emailReadByAnOlderBuildHasNoTextUntilReadAgain() = runBlocking {
        repo.markEmailRead("email:<b@bank>")
        assertNull(repo.storedEmail("email:<b@bank>"))
        assertTrue(repo.messageAlreadyImported("email:<b@bank>"))
        // Downloaded once more by a pass: now its text is kept.
        repo.saveEmailRead("email:<b@bank>", "Credit alert", null, 99L, "Rs 10 credited")
        assertEquals("Rs 10 credited", repo.storedEmail("email:<b@bank>")!!.body)
        assertNull(repo.storedEmail("email:<never@bank>"))
    }

    @Test fun batchInOneTransaction() = runBlocking {
        repo.inTransaction {
            repo.saveEmailRead("email:<c1>", "s", null, 1L, "one")
            repo.saveEmailRead("email:<c2>", "s", null, 2L, "two")
        }
        assertEquals("two", repo.storedEmail("email:<c2>")!!.body)
    }

    @Test fun migrationKeepsEmailsAlreadyRead() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(
                object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS `read_emails` (`sourceKey` TEXT NOT NULL, `readAt` INTEGER NOT NULL, PRIMARY KEY(`sourceKey`))")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            ).build(),
        )
        val sql = helper.writableDatabase
        sql.execSQL("INSERT INTO read_emails (sourceKey, readAt) VALUES ('email:<old>', 5)")
        AppDatabase.MIGRATION_12_13.migrate(sql)
        sql.query("SELECT sourceKey, readAt, subject, sender, receivedAt, body FROM read_emails").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("email:<old>", c.getString(0))
            assertEquals(5L, c.getLong(1))
            assertTrue(c.isNull(2))
            assertTrue(c.isNull(3))
            assertEquals(0L, c.getLong(4))
            assertTrue(c.isNull(5))
        }
        helper.close()
    }
}
