package dev.expensetracker.sync

import android.util.Base64
import android.util.Log
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Fetches bank alert emails with the Gmail API (read-only) and parses them on the phone.
 * Only gmail.googleapis.com is contacted; message contents never go anywhere else.
 */
private const val TAG = "ExpenseTracker.Gmail"

class GmailImporter(
    private val repo: TransactionRepository,
    private val settings: Settings,
    private val auth: GoogleAuth,
) {
    data class Result(val added: Int, val scanned: Int, val error: String?, val needsSignIn: Boolean = false)

    class GmailApiException(val code: Int, message: String) : IOException(message)

    /** Gmail search for transaction alerts. */
    private val searchTerms =
        "(debited OR credited OR spent OR withdrawn OR \"transaction\" OR UPI OR \"payment received\" OR refund OR txn)"

    /** Looks up the signed-in address; also proves the token and Gmail API work. */
    suspend fun profileEmail(token: String): String = withContext(Dispatchers.IO) {
        get(token, "users/me/profile").getString("emailAddress")
    }

    suspend fun sync(): Result {
        if (!settings.gmailConnected) return Result(0, 0, "Gmail is not connected")
        val r = syncInternal()
        settings.lastEmailCheckAt = System.currentTimeMillis()
        settings.lastEmailAdded = r.added
        settings.lastEmailScanned = r.scanned
        if (r.error == null) settings.clearGmailError() else settings.recordGmailError(r.error)
        Log.i(TAG, "sync: scanned=${r.scanned} added=${r.added} error=${r.error}")
        return r
    }

    private suspend fun syncInternal(): Result {
        val token = when (val a = auth.authorize()) {
            is GoogleAuth.Result.Token -> a.accessToken
            is GoogleAuth.Result.NeedsUser -> {
                settings.gmailNeedsSignIn = true
                settings.lastEmailStatus = "Sign-in expired"
                return Result(0, 0, "Google needs you to sign in again. Open Settings > Gmail > Sign in.", needsSignIn = true)
            }
            is GoogleAuth.Result.Failed -> {
                settings.lastEmailStatus = a.message
                return Result(0, 0, a.message)
            }
        }
        settings.gmailNeedsSignIn = false

        val since = settings.lastEmailScan.takeIf { it > 0 }?.minus(TimeUnit.DAYS.toMillis(2))
            ?: (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
        val startedAt = System.currentTimeMillis()
        var added = 0
        var scanned = 0
        return try {
            withContext(Dispatchers.IO) {
                val q = "after:${since / 1000} $searchTerms"
                var pageToken: String? = null
                do {
                    val path = buildString {
                        append("users/me/messages?maxResults=100&q=").append(enc(q))
                        pageToken?.let { append("&pageToken=").append(enc(it)) }
                    }
                    val page = get(token, path)
                    val ids = page.optJSONArray("messages")
                    for (i in 0 until (ids?.length() ?: 0)) {
                        val id = ids!!.getJSONObject(i).getString("id")
                        scanned++
                        if (repo.messageAlreadyImported("email:$id")) continue
                        if (ingest(token, id)) added++
                    }
                    pageToken = page.optString("nextPageToken").takeIf { it.isNotBlank() }
                } while (pageToken != null)
            }
            settings.lastEmailScan = startedAt
            settings.lastEmailStatus = "OK, checked $scanned emails"
            Result(added, scanned, null)
        } catch (e: GmailApiException) {
            val msg = explain(e)
            settings.lastEmailStatus = msg
            if (e.code == 401) settings.gmailNeedsSignIn = true
            Result(added, scanned, msg, needsSignIn = e.code == 401)
        } catch (e: IOException) {
            settings.lastEmailStatus = "Network error: ${e.message}"
            Result(added, scanned, "Couldn't reach Gmail: ${e.message}")
        }
    }

    private suspend fun ingest(token: String, id: String): Boolean {
        val msg = get(token, "users/me/messages/$id?format=full")
        val payload = msg.getJSONObject("payload")
        val headers = payload.optJSONArray("headers")
        var from: String? = null
        var subject = ""
        for (i in 0 until (headers?.length() ?: 0)) {
            val h = headers!!.getJSONObject(i)
            when (h.optString("name").lowercase()) {
                "from" -> from = h.optString("value")
                "subject" -> subject = h.optString("value")
            }
        }
        val fromAddress = from?.let { Regex("<([^>]+)>").find(it)?.groupValues?.get(1) ?: it }
        val body = extractText(payload)
        // Alert details are near the top; footers often carry promo text that confuses parsing.
        val text = "$subject. ${body.take(900)}"
        val time = msg.optString("internalDate").toLongOrNull() ?: System.currentTimeMillis()
        return repo.ingestMessage(text, fromAddress, time, Sources.EMAIL, "email:$id")
    }

    private fun extractText(part: JSONObject): String {
        val mime = part.optString("mimeType")
        val data = part.optJSONObject("body")?.optString("data").orEmpty()
        val parts = part.optJSONArray("parts")
        return when {
            mime == "text/plain" && data.isNotEmpty() -> decode(data)
            mime == "text/html" && data.isNotEmpty() -> htmlToText(decode(data))
            parts != null -> {
                val children = (0 until parts.length()).map { parts.getJSONObject(it) }
                if (mime == "multipart/alternative") {
                    // Prefer plain text when the email has both.
                    val plain = children.firstOrNull { it.optString("mimeType") == "text/plain" }
                    extractText(plain ?: children.first())
                } else {
                    children.joinToString(" ") { extractText(it) }
                }
            }
            else -> ""
        }
    }

    private fun decode(b64: String): String =
        String(Base64.decode(b64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)

    private fun get(token: String, path: String): JSONObject {
        val conn = URL("https://gmail.googleapis.com/gmail/v1/$path").openConnection() as HttpURLConnection
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw GmailApiException(code, err)
            }
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    fun explain(e: GmailApiException): String = when {
        e.code == 401 -> "Google needs you to sign in again. Open Settings > Gmail > Sign in."
        e.code == 403 && (e.message.orEmpty().contains("accessNotConfigured") || e.message.orEmpty().contains("SERVICE_DISABLED")) ->
            "The Gmail API isn't enabled in your Google Cloud project. Enable it under APIs & Services > Library."
        e.code == 403 -> "Google refused Gmail access (403). Check that you're a test user on the Cloud project."
        e.code == 429 -> "Gmail rate limit hit. It will retry later."
        else -> "Gmail error ${e.code}"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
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
