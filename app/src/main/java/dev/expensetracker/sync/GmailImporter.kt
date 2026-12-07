package dev.expensetracker.sync

import android.util.Log
import com.sun.mail.imap.IMAPFolder
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.FolderClosedException
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.StoreClosedException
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

    /**
     * Fetches new alerts. Only one sync runs at a time (app open, Connect and the background job
     * can all ask at once); a second caller waits, then finds little left to do.
     */
    suspend fun sync(): Result = syncLock.withLock {
        if (!settings.gmailConnected) return@withLock Result(0, 0, "Gmail is not connected")
        if (settings.emailRescanVersion < EMAIL_RESCAN_VERSION) {
            // Earlier builds marked a scan done even when email bodies couldn't be read: read the
            // whole window again. Emails already imported are skipped without downloading them.
            settings.lastEmailScan = 0
            settings.emailRescanVersion = EMAIL_RESCAN_VERSION
        }
        val r = withContext(Dispatchers.IO) { syncInternal() }
        settings.lastEmailCheckAt = System.currentTimeMillis()
        settings.lastEmailAdded = r.added
        settings.lastEmailScanned = r.scanned
        if (r.error == null) settings.clearGmailError() else settings.recordGmailError(r.error)
        Log.i(TAG, "sync: scanned=${r.scanned} added=${r.added} error=${r.error}")
        r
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
        val address = settings.gmailAddress
        return try {
            // 1. Find the alert emails and keep the ones not imported yet, by UID.
            val pending = ArrayList<Pair<Long, String>>()
            withMailbox(address, password) { folder ->
                val found = folder.search(AndTerm(ReceivedDateTerm(ComparisonTerm.GE, Date(since)), alertTerm()))
                folder.fetch(found, FetchProfile().apply {
                    add(UIDFolder.FetchProfileItem.UID)
                    add("Message-ID")
                })
                val uids = folder as UIDFolder
                for (msg in found) {
                    scanned++
                    val key = "email:" + messageKey(msg, folder)
                    if (!repo.messageAlreadyImported(key)) pending += uids.getUID(msg) to key
                }
            }
            settings.gmailNeedsSignIn = false
            Log.i(TAG, "found $scanned alert emails, ${pending.size} new")

            // 2. Download and parse the new ones in small batches. If Gmail drops the connection,
            //    log in again and carry on from the batch that failed.
            var reconnects = 0
            var next = 0
            while (next < pending.size) {
                try {
                    withMailbox(address, password) { folder ->
                        while (next < pending.size) {
                            val batch = pending.subList(next, minOf(next + BATCH, pending.size))
                            val keys = batch.toMap()
                            val msgs = (folder as UIDFolder).getMessagesByUID(batch.map { it.first }.toLongArray())
                                .filterNotNull().toTypedArray()
                            // Structure of the whole batch in one round trip.
                            folder.fetch(msgs, FetchProfile().apply {
                                add(FetchProfile.Item.ENVELOPE)
                                add(FetchProfile.Item.CONTENT_INFO)
                            })
                            for (msg in msgs) {
                                val key = keys[folder.getUID(msg)] ?: continue
                                if (ingest(msg, key)) added++
                            }
                            next += batch.size
                        }
                    }
                } catch (e: MessagingException) {
                    if (!isConnectionLoss(e) || ++reconnects > MAX_RECONNECTS) throw e
                    Log.w(TAG, "connection lost at ${next}/${pending.size}, reconnecting ($reconnects)")
                }
            }
            // Only a complete pass moves the window on, so nothing is skipped for good.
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
            Result(added, scanned, "Couldn't read all of Gmail (${e.javaClass.simpleName}). It will try again later.")
        }
    }

    /** Logs in, opens All Mail read-only, runs [block], and always closes the connection. */
    private suspend fun <T> withMailbox(address: String, password: String, block: suspend (IMAPFolder) -> T): T {
        val store = connect(address, password)
        try {
            val folder = allMail(store) as IMAPFolder
            folder.open(Folder.READ_ONLY)
            try {
                return block(folder)
            } finally {
                if (folder.isOpen) runCatching { folder.close(false) }
            }
        } finally {
            runCatching { store.close() }
        }
        else -> ""
    }

    private fun isConnectionLoss(e: Throwable?): Boolean {
        var t = e
        while (t != null) {
            if (t is FolderClosedException || t is StoreClosedException || t is java.io.IOException) return true
            t = t.cause
        }
        return false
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
            // A dropped connection is handled by the caller (it reconnects); anything else is a
            // badly formed email, which is parsed from its subject alone.
            if (isConnectionLoss(e)) throw e
            Log.w(TAG, "couldn't read body of an email from ${(msg.from?.firstOrNull() as? InternetAddress)?.address?.substringAfter('@')}: $e")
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
        private const val BATCH = 50
        private const val MAX_RECONNECTS = 5
        /** Bump to make every phone read its whole Gmail window again once. */
        private const val EMAIL_RESCAN_VERSION = 1
        private val syncLock = Mutex()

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
