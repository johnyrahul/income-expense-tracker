package dev.expensetracker.sync

import android.util.Log
import com.sun.mail.imap.IMAPFolder
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm

private const val TAG = "ExpenseTracker.Gmail"

/**
 * Reads bank and card alert emails from Gmail over IMAP with a Google app password, and parses
 * them on the phone. It only connects to imap.gmail.com, opens the mailbox read-only (nothing is
 * marked read, moved or deleted), and the password never leaves the phone except to log in.
 */
class GmailImporter(
    private val repo: TransactionRepository,
    private val settings: Settings,
) {
    data class Result(val added: Int, val scanned: Int, val error: String?, val needsSignIn: Boolean = false)

    /**
     * Checks an address and app password by logging in. Returns null when it works, otherwise a
     * message for the user.
     */
    suspend fun testLogin(address: String, appPassword: String): String? = withContext(Dispatchers.IO) {
        try {
            connect(address, appPassword).close()
            null
        } catch (e: AuthenticationFailedException) {
            Log.w(TAG, "login rejected: ${e.message}")
            LOGIN_REJECTED
        } catch (e: MessagingException) {
            Log.w(TAG, "login failed", e)
            "Couldn't reach Gmail: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    suspend fun sync(): Result {
        if (!settings.gmailConnected) return Result(0, 0, "Gmail is not connected")
        val r = withContext(Dispatchers.IO) { syncInternal() }
        settings.lastEmailCheckAt = System.currentTimeMillis()
        settings.lastEmailAdded = r.added
        settings.lastEmailScanned = r.scanned
        if (r.error == null) settings.clearGmailError() else settings.recordGmailError(r.error)
        Log.i(TAG, "sync: scanned=${r.scanned} added=${r.added} error=${r.error}")
        return r
    }

    private suspend fun syncInternal(): Result {
        val password = settings.gmailAppPassword
        if (password.isBlank()) {
            settings.gmailNeedsSignIn = true
            return Result(0, 0, "Enter your Gmail app password again in Settings.", needsSignIn = true)
        }
        // Look back 2 days past the last scan: Gmail's IMAP date search works in whole days.
        val since = settings.lastEmailScan.takeIf { it > 0 }?.minus(TimeUnit.DAYS.toMillis(2))
            ?: (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
        val startedAt = System.currentTimeMillis()
        var added = 0
        var scanned = 0
        return try {
            val store = connect(settings.gmailAddress, password)
            settings.gmailNeedsSignIn = false
            try {
                val folder = allMail(store)
                folder.open(Folder.READ_ONLY)
                try {
                    val found = folder.search(AndTerm(ReceivedDateTerm(ComparisonTerm.GE, Date(since)), alertTerm()))
                    // Envelopes in one round trip; bodies are fetched only for new messages.
                    folder.fetch(found, FetchProfile().apply {
                        add(FetchProfile.Item.ENVELOPE)
                        add(UIDFolder.FetchProfileItem.UID)
                        add("Message-ID")
                    })
                    for (msg in found) {
                        scanned++
                        val key = "email:" + messageKey(msg, folder)
                        if (repo.messageAlreadyImported(key)) continue
                        if (ingest(msg, key)) added++
                    }
                } finally {
                    folder.close(false)
                }
            } finally {
                store.close()
            }
            settings.lastEmailScan = startedAt
            settings.lastEmailStatus = "OK, checked $scanned emails"
            Result(added, scanned, null)
        } catch (e: AuthenticationFailedException) {
            Log.w(TAG, "login rejected during sync: ${e.message}")
            settings.gmailNeedsSignIn = true
            settings.lastEmailStatus = "Login failed"
            Result(added, scanned, LOGIN_REJECTED, needsSignIn = true)
        } catch (e: MessagingException) {
            Log.w(TAG, "sync failed", e)
            settings.lastEmailStatus = "Error: ${e.message}"
            Result(added, scanned, "Couldn't read Gmail: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Alerts are matched on the subject, or on the sender being a bank or card issuer. */
    private fun alertTerm(): SearchTerm = OrTerm(
        (SUBJECT_WORDS.map { SubjectTerm(it) } + SENDER_PARTS.map { FromStringTerm(it) }).toTypedArray<SearchTerm>(),
    )

    /**
     * Gmail's "All Mail" folder, so alerts that filters skip the inbox for are found too. Its
     * name depends on the account's language, so it is found by its \All flag.
     */
    private fun allMail(store: Store): Folder {
        val all = store.defaultFolder.list("*").firstOrNull { f ->
            (f as? IMAPFolder)?.attributes?.any { it.equals("\\All", ignoreCase = true) } == true
        }
        return all ?: store.getFolder("INBOX")
    }

    private fun messageKey(msg: Message, folder: Folder): String =
        msg.getHeader("Message-ID")?.firstOrNull()?.trim()
            ?: "uid:${(folder as? UIDFolder)?.getUID(msg)}:${msg.receivedDate?.time}"

    private suspend fun ingest(msg: Message, key: String): Boolean {
        val from = (msg.from?.firstOrNull() as? InternetAddress)?.address
        val body = try {
            extractText(msg)
        } catch (e: Exception) {
            Log.w(TAG, "couldn't read body of ${msg.subject}", e)
            ""
        }
        // Alert details are near the top; footers often carry promo text that confuses parsing.
        val text = "${msg.subject.orEmpty()}. ${body.take(900)}"
        val time = (msg.receivedDate ?: msg.sentDate ?: Date()).time
        return repo.ingestMessage(text, from, time, Sources.EMAIL, key)
    }

    private fun connect(address: String, password: String): Store {
        val session = Session.getInstance(
            Properties().apply {
                put("mail.store.protocol", "imaps")
                put("mail.imaps.host", HOST)
                put("mail.imaps.port", "993")
                put("mail.imaps.ssl.enable", "true")
                put("mail.imaps.ssl.checkserveridentity", "true")
                put("mail.imaps.connectiontimeout", "20000")
                put("mail.imaps.timeout", "60000")
            },
        )
        // App passwords are shown with spaces ("abcd efgh ijkl mnop"); Gmail wants them without.
        return session.getStore("imaps").apply { connect(HOST, address.trim(), password.filterNot { it.isWhitespace() }) }
    }

    private fun extractText(part: Part): String = when {
        part.isMimeType("text/plain") -> part.content as? String ?: ""
        part.isMimeType("text/html") -> htmlToText(part.content as? String ?: "")
        part.isMimeType("multipart/alternative") -> {
            val mp = part.content as Multipart
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            // Prefer the plain-text version when the email has both.
            (parts.firstOrNull { it.isMimeType("text/plain") } ?: parts.firstOrNull())?.let { extractText(it) } ?: ""
        }
        part.isMimeType("multipart/*") -> {
            val mp = part.content as Multipart
            (0 until mp.count).joinToString(" ") { extractText(mp.getBodyPart(it)) }
        }
        else -> ""
    }

    companion object {
        private const val HOST = "imap.gmail.com"

        const val LOGIN_REJECTED =
            "Gmail rejected the login. Check the address, and use an app password (not your normal Gmail password)."

        private val SUBJECT_WORDS = listOf(
            "debited", "credited", "debit", "credit", "transaction", "txn", "spent", "payment", "alert",
            "upi", "withdraw", "purchase", "refund", "received", "statement",
        )

        /** Parts of bank and card issuer sender addresses (matched anywhere in From). */
        private val SENDER_PARTS = listOf(
            "hdfcbank", "axisbank", "icicibank", "sbi.co.in", "sbicard", "kotak", "federalbank", "yesbank",
            "idfcfirstbank", "dcbbank", "bankofbaroda", "airtel", "indusind", "aubank", "rblbank", "pnb",
            "canarabank", "unionbank", "idbibank", "scapia", "getonecard", "hsbc", "sc.com", "citi",
        )

        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#8377;", "₹").replace("&#x20B9;", "₹")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
