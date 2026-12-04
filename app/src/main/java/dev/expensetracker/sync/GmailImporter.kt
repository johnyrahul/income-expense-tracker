package dev.expensetracker.sync

import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import java.util.Date
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.AuthenticationFailedException
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.OrTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm

/**
 * Reads bank alert emails straight from Gmail over IMAP using an app password.
 * Connects only to imap.gmail.com, opens the inbox read-only, and parses on the phone.
 */
class GmailImporter(
    private val repo: TransactionRepository,
    private val settings: Settings,
) {
    data class Result(val added: Int, val scanned: Int, val error: String?)

    private val subjectKeywords = listOf(
        "debited", "credited", "debit", "credit", "transaction", "spent", "payment", "alert",
        "upi", "withdraw", "txn", "purchase", "refund", "received",
    )

    /** Must be called off the main thread. */
    fun testLogin(address: String, appPassword: String): String? = try {
        connect(address, appPassword).close()
        null
    } catch (e: AuthenticationFailedException) {
        "Gmail rejected the login. Check the address and that you used an app password (not your normal password)."
    } catch (e: Exception) {
        "Could not reach Gmail: ${e.message}"
    }

    suspend fun sync(): Result {
        if (!settings.gmailConfigured) return Result(0, 0, "Gmail is not set up")
        val since = settings.lastEmailScan.takeIf { it > 0 }?.minus(TimeUnit.DAYS.toMillis(2))
            ?: (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
        val startedAt = System.currentTimeMillis()
        var added = 0
        var scanned = 0
        try {
            val store = connect(settings.gmailAddress, settings.gmailAppPassword)
            try {
                val inbox = store.getFolder("INBOX")
                inbox.open(Folder.READ_ONLY)
                val term: SearchTerm = AndTerm(
                    ReceivedDateTerm(ComparisonTerm.GE, Date(since)),
                    OrTerm(subjectKeywords.map<String, SearchTerm> { SubjectTerm(it) }.toTypedArray()),
                )
                for (msg in inbox.search(term)) {
                    scanned++
                    if (ingest(msg)) added++
                }
                inbox.close(false)
            } finally {
                store.close()
            }
            settings.lastEmailScan = startedAt
            settings.lastEmailStatus = "OK"
            return Result(added, scanned, null)
        } catch (e: AuthenticationFailedException) {
            settings.lastEmailStatus = "Login failed"
            return Result(added, scanned, "Gmail rejected the login. Re-enter your app password in Settings.")
        } catch (e: Exception) {
            settings.lastEmailStatus = "Error: ${e.message}"
            return Result(added, scanned, e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun ingest(msg: Message): Boolean {
        val from = (msg.from?.firstOrNull() as? InternetAddress)?.address
        val id = msg.getHeader("Message-ID")?.firstOrNull() ?: "${from}:${msg.receivedDate?.time}:${msg.subject}"
        val body = extractText(msg)
        // Alert details are near the top; footers often carry promo text that confuses parsing.
        val text = "${msg.subject.orEmpty()}. ${body.take(900)}"
        val time = (msg.receivedDate ?: msg.sentDate ?: Date()).time
        return repo.ingestMessage(text, from, time, Sources.EMAIL, "email:$id")
    }

    private fun connect(address: String, password: String) = Session.getInstance(
        Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", "imap.gmail.com")
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.connectiontimeout", "20000")
            put("mail.imaps.timeout", "30000")
        },
    ).getStore("imaps").apply { connect("imap.gmail.com", address, password) }

    private fun extractText(part: Part): String {
        return when {
            part.isMimeType("text/plain") -> part.content as? String ?: ""
            part.isMimeType("text/html") -> htmlToText(part.content as? String ?: "")
            part.isMimeType("multipart/alternative") -> {
                val mp = part.content as Multipart
                // Prefer plain text when present.
                val parts = (0 until mp.count).map { mp.getBodyPart(it) }
                parts.firstOrNull { it.isMimeType("text/plain") }?.let { extractText(it) }
                    ?: parts.firstOrNull()?.let { extractText(it) } ?: ""
            }
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                (0 until mp.count).joinToString(" ") { extractText(mp.getBodyPart(it)) }
            }
            else -> ""
        }
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#8377;", "₹").replace("&#x20B9;", "₹")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("\\s+"), " ")
        .trim()
}
