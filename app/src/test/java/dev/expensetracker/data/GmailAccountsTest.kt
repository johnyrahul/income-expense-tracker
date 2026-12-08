package dev.expensetracker.data

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Several Gmail accounts, each with its own scan state; the single account of older builds carries over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GmailAccountsTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit { clear() }
    }

    @Test fun singleAccountOfAnOlderBuildBecomesTheFirstInTheList() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit {
            putString("gmail_address", "me@gmail.com")
            putLong("last_email_scan", 1234L)
            putBoolean("gmail_needs_sign_in", true)
            putInt("last_email_added", 7)
        }
        val s = Settings(context)
        assertEquals(listOf("me@gmail.com"), s.gmailAccounts)
        val a = s.gmail("me@gmail.com")
        assertEquals(1234L, a.lastScan)
        assertTrue(a.needsSignIn)
        assertEquals(7, a.lastAdded)
        assertFalse(s.gmailCanSync)
        // Read again: nothing is moved twice.
        assertEquals(listOf("me@gmail.com"), Settings(context).gmailAccounts)
    }

    @Test fun accountsKeepTheirOwnStateAndCanBeRemoved() {
        val s = Settings(context)
        s.addGmailAccount("one@gmail.com")
        s.addGmailAccount("two@gmail.com")
        s.addGmailAccount("ONE@gmail.com")
        assertEquals(listOf("one@gmail.com", "two@gmail.com"), s.gmailAccounts)
        s.gmail("one@gmail.com").lastScan = 100L
        s.gmail("two@gmail.com").lastScan = 200L
        s.gmail("one@gmail.com").needsSignIn = true
        assertTrue(s.gmailCanSync)
        assertEquals(100L, s.gmail("one@gmail.com").lastScan)
        assertEquals(200L, s.gmail("two@gmail.com").lastScan)

        s.removeGmailAccount("one@gmail.com")
        assertEquals(listOf("two@gmail.com"), s.gmailAccounts)
        assertEquals(0L, s.gmail("one@gmail.com").lastScan)
        assertFalse(s.gmail("one@gmail.com").needsSignIn)
    }
}
