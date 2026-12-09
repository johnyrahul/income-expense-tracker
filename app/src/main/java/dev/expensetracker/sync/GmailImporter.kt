package dev.expensetracker.sync

import android.util.Log
import com.sun.mail.imap.IMAPFolder
import dev.expensetracker.data.Settings
import dev.expensetracker.data.Sources
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.parser.Rules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
import javax.mail.FolderNotFoundException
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

    /** What a running sync is doing, for the progress shown in the app. [total] is 0 until known. */
    data class Progress(val stage: String, val done: Int = 0, val total: Int = 0, val account: String? = null)

    /** The account the running sync is reading, for [Progress.account]. */
    @Volatile private var currentAccount: String? = null

    private fun show(stage: String, done: Int = 0, total: Int = 0) {
        _progress.value = Progress(stage, done, total, currentAccount)
    }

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
    suspend fun sync(): Result {
        val askedAt = System.currentTimeMillis()
        return syncLock.withLock {
            // Another sync finished while this one waited (app open and the background job at
            // once): don't log in again straight away, which Gmail may refuse. Unless an account
            // was asked for meanwhile.
            if (queue.value.isEmpty()) lastResult?.takeIf { lastFinishedAt >= askedAt }?.let { return@withLock it }
            try {
                _progress.value = Progress("Connecting to Gmail…")
                syncLocked().also {
                    lastResult = it
                    lastFinishedAt = System.currentTimeMillis()
                }
            } finally {
                _progress.value = null
            }
        }
    }

    private suspend fun syncLocked(): Result {
        val accounts = settings.gmailAccounts
        if (accounts.isEmpty()) return Result(0, 0, "Gmail is not connected")
        if (settings.emailRescanVersion < EMAIL_RESCAN_VERSION) {
            // Earlier builds marked a scan done even when email bodies couldn't be read: read the
            // whole window again. Emails already imported are skipped without downloading them.
            // Version 1: read everything again (bodies were skipped). Version 2: re-read only the
            // emails stored without their body (some bank emails' text wasn't found). Version 3:
            // read everything again once, for alerts earlier parsers skipped (Scapia, ICICI and
            // Amazon Pay emails, Axis alerts whose footer mentions an OTP), and to keep the text of
            // emails that matched an SMS transaction.
            // Version 4: SMS data removed; transactions that kept their SMS text get the email's.
            // Version 5: re-read emails stored as blank padding (Axis, before bodies were squeezed).
            // Version 6: search the whole window again for "units allocated" emails (Groww SIPs).
            if (settings.emailRescanVersion < 3) repo.forgetReadEmails()
            accounts.forEach { settings.gmail(it).lastScan = 0 }
            settings.emailBodyRefreshPending = true
            settings.emailRescanVersion = EMAIL_RESCAN_VERSION
        }
        // Each account in turn; a failing one doesn't stop the others. With nothing asked for (the
        // background job), every account; otherwise the accounts asked for, including ones asked
        // for while this sync runs (a sync asked for meanwhile isn't started separately).
        val everyAccount = queue.value.isEmpty()
        fun wanted(address: String) = everyAccount || address in queue.value
        val synced = mutableListOf<String>()
        val results = mutableListOf<Result>()
        try {
            while (true) {
                val address = settings.gmailAccounts.firstOrNull { it !in synced && wanted(it) } ?: break
                synced += address
                currentAccount = address
                results += syncAccount(address, several = settings.gmailAccounts.size > 1)
                queue.update { it - address }
            }
        } finally {
            currentAccount = null
            queue.update { q -> q.filter { it in settings.gmailAccounts && it !in synced }.toSet() }
        }
        settings.lastEmailCheckAt = System.currentTimeMillis()
        // Emails stored without their body are re-read until every account has had a full pass.
        if (settings.emailBodyRefreshPending && settings.gmailAccounts.all { it in synced } && results.all { it.error == null }) {
            settings.emailBodyRefreshPending = false
        }
        // With several accounts, each error says which account it is about.
        val errors = results.mapIndexedNotNull { i, r -> r.error?.let { if (synced.size > 1) "${synced[i]}: $it" else it } }
        return Result(
            added = results.sumOf { it.added },
            scanned = results.sumOf { it.scanned },
            error = errors.joinToString("\n").ifEmpty { null },
            needsSignIn = results.any { it.needsSignIn },
        )
    }

    private suspend fun syncAccount(address: String, several: Boolean): Result {
        val account = settings.gmail(address)
        if (account.needsSignIn) return Result(0, 0, LOGIN_REJECTED, needsSignIn = true)
        val r = withContext(Dispatchers.IO) { syncInternal(account, label = if (several) address else null) }
        account.lastCheckAt = System.currentTimeMillis()
        // A sync that failed before searching keeps the last real counts.
        if (r.scanned > 0 || r.error == null) {
            account.lastAdded = r.added
            account.lastScanned = r.scanned
        }
        if (r.error == null) account.clearError() else account.recordError(r.error)
        Log.i(TAG, "sync ${address.substringAfter('@')}: scanned=${r.scanned} added=${r.added} error=${r.error}")
        return r
    }

    private suspend fun syncInternal(account: Settings.GmailAccount, label: String?): Result {
        val address = account.address
        val password = account.appPassword
        if (password.isBlank()) {
            account.needsSignIn = true
            return Result(0, 0, "Enter the Gmail app password for $address again in Settings.", needsSignIn = true)
        }
        // Look back 2 days past the last scan: Gmail's IMAP date search works in whole days.
        val since = account.lastScan.takeIf { it > 0 }?.minus(TimeUnit.DAYS.toMillis(2))
            ?: (System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
        val startedAt = System.currentTimeMillis()
        var added = 0
        var scanned = 0
        // "Checking emails (a@gmail.com)" when there is more than one account.
        fun stage(text: String) = if (label == null) text else "$text ($label)"
        return try {
            // 1. Find the alert emails and keep the ones not imported yet, by UID.
            val pending = ArrayList<Pair<Long, String>>()
            // Emails already stored without their body, read again to fill it in.
            val refresh = HashSet<String>()
            val refreshBodies = settings.emailBodyRefreshPending
            // Emails read before statements were recorded: read once more, for statements only.
            val statementOnly = HashSet<String>()
            val scanStatements = account.statementScanVersion < STATEMENT_SCAN_VERSION
            // Platform emails read before they were understood: read once more, even though read.
            val reread = HashSet<String>()
            val scanPlatforms = account.platformScanVersion < PLATFORM_SCAN_VERSION
            // Emails a one-time pass reads again whose text is already on the phone: no download.
            val local = ArrayList<String>()
            // Where All Mail stood when this pass started; saved once the pass is complete.
            var seenValidity = 0L
            var seenNext = 0L
            // With no one-time pass due, ask only for emails added since the last complete pass.
            val incremental = account.lastScan > 0 && account.uidValidity > 0 && account.uidNext > 0 &&
                !refreshBodies && !scanStatements && !scanPlatforms
            withRetries("search") { withMailbox(account, password) { folder ->
                show(stage("Looking for bank alert emails…"))
                pending.clear()
                refresh.clear()
                statementOnly.clear()
                reread.clear()
                local.clear()
                scanned = 0
                seenValidity = folder.uidValidity
                seenNext = folder.uidNext
                val found = when {
                    incremental && seenValidity == account.uidValidity && seenNext > 0 -> {
                        if (seenNext <= account.uidNext) {
                            emptyArray<Message>()
                        } else {
                            // "UID n:*" also returns the newest email when none is that new: filter.
                            val added = folder.getMessagesByUID(account.uidNext, UIDFolder.LASTUID)
                                .filterNotNull().filter { folder.getUID(it) >= account.uidNext }.toTypedArray()
                            if (added.isEmpty()) emptyArray<Message>() else folder.search(alertTerm(), added)
                        }
                    }
                    else -> folder.search(AndTerm(ReceivedDateTerm(ComparisonTerm.GE, Date(since)), alertTerm()))
                }
                folder.fetch(found, FetchProfile().apply {
                    add(UIDFolder.FetchProfileItem.UID)
                    add("Message-ID")
                })
                val uids = folder as UIDFolder
                for (msg in found) {
                    scanned++
                    if (scanned % 100 == 0) show(stage("Checking emails"), scanned, found.size)
                    val key = "email:" + messageKey(msg, folder)
                    if (!repo.messageAlreadyImported(key)) {
                        pending += uids.getUID(msg) to key
                    } else if (refreshBodies && repo.emailBodyMissing(key)) {
                        pending += uids.getUID(msg) to key
                        refresh += key
                    }
                }
                if (scanStatements) {
                    // Past statement emails were read but skipped (they aren't transactions).
                    val statementSince = Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
                    val candidates = folder.search(AndTerm(ReceivedDateTerm(ComparisonTerm.GE, statementSince), statementTerm()))
                    folder.fetch(candidates, FetchProfile().apply {
                        add(UIDFolder.FetchProfileItem.UID)
                        add("Message-ID")
                    })
                    val queued = pending.map { it.second }.toHashSet()
                    for (msg in candidates) {
                        val key = "email:" + messageKey(msg, folder)
                        if (key in queued || repo.statementKnown(key) || repo.isTransaction(key)) continue
                        statementOnly += key
                        if (repo.storedEmail(key) != null) local += key else pending += uids.getUID(msg) to key
                    }
                    Log.i(TAG, "statement pass: ${statementOnly.size} past emails to check")
                }
                if (scanPlatforms) {
                    // Bond platform emails (Wint Wealth) were read before they could be parsed.
                    val platformSince = Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(Settings.INITIAL_LOOKBACK_DAYS))
                    val candidates = folder.search(AndTerm(ReceivedDateTerm(ComparisonTerm.GE, platformSince), platformTerm()))
                    folder.fetch(candidates, FetchProfile().apply {
                        add(UIDFolder.FetchProfileItem.UID)
                        add("Message-ID")
                    })
                    val queued = pending.map { it.second }.toHashSet()
                    for (msg in candidates) {
                        val key = "email:" + messageKey(msg, folder)
                        if (key in queued || key in statementOnly || repo.messageAlreadyImported(key, ignoreRead = true)) continue
                        reread += key
                        if (repo.storedEmail(key) != null) local += key else pending += uids.getUID(msg) to key
                    }
                    Log.i(TAG, "platform pass: ${reread.size} past emails to check")
                }
            } }
            account.needsSignIn = false
            Log.i(TAG, "found $scanned alert emails${if (incremental) " (new since last sync)" else ""}, ${pending.size} to download, ${local.size} to re-read from the phone")

            // 2. One-time passes over emails whose text is on the phone: no download needed.
            for ((n, chunk) in local.chunked(BATCH).withIndex()) {
                show(stage("Reading saved emails"), n * BATCH, local.size)
                val emails = chunk.mapNotNull { key -> repo.storedEmail(key)?.let { key to EmailText(it.subject.orEmpty(), it.sender, it.receivedAt, it.body.orEmpty()) } }
                repo.inTransaction {
                    for ((key, e) in emails) {
                        if (process(e, key, statementOnly = key in statementOnly, reread = key in reread)) added++
                    }
                }
            }

            // 3. Download and parse the new ones in small batches. If Gmail drops the connection,
            //    log in again and carry on from the batch that failed.
            var reconnects = 0
            var next = 0
            while (next < pending.size) {
                try {
                    withMailbox(account, password) { folder ->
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
                            // Download the batch first, then store it in one database transaction,
                            // so open screens update once per batch rather than once per email.
                            val emails = ArrayList<Pair<String, EmailText>>(msgs.size)
                            for ((i, msg) in msgs.withIndex()) {
                                show(stage("Reading emails"), next + i + 1, pending.size)
                                val key = keys[folder.getUID(msg)] ?: continue
                                emails += key to read(msg)
                            }
                            repo.inTransaction {
                                for ((key, e) in emails) {
                                    if (process(e, key, refresh = key in refresh, statementOnly = key in statementOnly, reread = key in reread)) added++
                                }
                            }
                            next += batch.size
                        }
                    }
                } catch (e: MessagingException) {
                    if (!isConnectionLoss(e) || reconnects >= RECONNECT_WAITS_SECONDS.size) throw e
                    val wait = RECONNECT_WAITS_SECONDS[reconnects++]
                    // Wait before logging in again: an instant retry fails the same way.
                    Log.w(TAG, "connection lost at ${next}/${pending.size} (${causes(e)}), reconnecting in ${wait}s ($reconnects)")
                    show(stage("Gmail dropped the connection, trying again in ${wait}s"), next, pending.size)
                    delay(wait * 1000L)
                }
            }
            // Only a complete pass moves the window on, so nothing is skipped for good.
            account.lastScan = startedAt
            if (seenValidity > 0 && seenNext > 0) {
                account.uidValidity = seenValidity
                account.uidNext = seenNext
            }
            if (scanStatements) account.statementScanVersion = STATEMENT_SCAN_VERSION
            if (scanPlatforms) account.platformScanVersion = PLATFORM_SCAN_VERSION
            if (refreshBodies) Log.i(TAG, "re-read ${refresh.size} emails stored without their body")
            account.status = "OK, checked $scanned emails"
            Result(added, scanned, null)
        } catch (e: AuthenticationFailedException) {
            Log.w(TAG, "login rejected during sync: ${e.message}")
            account.needsSignIn = true
            account.status = "Login failed"
            Result(added, scanned, LOGIN_REJECTED, needsSignIn = true)
        } catch (e: MessagingException) {
            // Log the cause chain as text: Android drops the stack trace of some network errors
            // (e.g. UnknownHostException), which hides why the connection failed.
            Log.w(TAG, "sync failed: ${causes(e)}", e)
            account.status = "Error: ${causes(e)}"
            Result(added, scanned, "Couldn't read all of Gmail (${e.javaClass.simpleName}). It will try again later.")
        }
    }

    /** Logs in, opens All Mail read-only, runs [block], and always closes the connection. */
    private suspend fun <T> withMailbox(account: Settings.GmailAccount, password: String, block: suspend (IMAPFolder) -> T): T {
        val store = connect(account.address, password)
        try {
            val folder = openAllMail(store, account)
            try {
                return block(folder)
            } finally {
                if (folder.isOpen) runCatching { folder.close(false) }
            }
        } finally {
            runCatching { store.close() }
        }
    }

    /** Runs [block], logging in again after a short wait when the connection fails. */
    private suspend fun <T> withRetries(what: String, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: MessagingException) {
                if (e is AuthenticationFailedException || !isConnectionLoss(e) || attempt >= 3) throw e
                val wait = RECONNECT_WAITS_SECONDS[attempt++]
                Log.w(TAG, "$what failed (${causes(e)}), retrying in ${wait}s")
                show("Couldn't reach Gmail, trying again in ${wait}s")
                delay(wait * 1000L)
            }
        }
    }

    /** "MailConnectException: ... <- UnknownHostException: ..." for the log. */
    private fun causes(e: Throwable): String =
        generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(5)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }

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

    /** Investment platforms' emails, for the one-time pass over past ones. */
    private fun platformTerm(): SearchTerm = OrTerm(PLATFORM_SENDERS.map { FromStringTerm(it) }.toTypedArray<SearchTerm>())

    /** Card statement emails, for the one-time pass over past ones. */
    private fun statementTerm(): SearchTerm = OrTerm(
        arrayOf<SearchTerm>(SubjectTerm("statement"), SubjectTerm("bill"), SubjectTerm("due")),
    )

    /**
     * Gmail's "All Mail" folder, so alerts that filters skip the inbox for are found too. Its
     * name depends on the account's language, so it is found by its \All flag.
     */
    private fun openAllMail(store: Store, account: Settings.GmailAccount): IMAPFolder {
        // The folder's name is remembered, which saves listing every folder on each login.
        val known = account.allMailFolder
        if (known.isNotEmpty()) {
            val f = store.getFolder(known) as IMAPFolder
            try {
                f.open(Folder.READ_ONLY)
                return f
            } catch (e: FolderNotFoundException) {
                account.allMailFolder = ""
            }
        }
        val f = allMail(store) as IMAPFolder
        f.open(Folder.READ_ONLY)
        if (f.fullName != "INBOX") account.allMailFolder = f.fullName
        return f
    }

    private fun allMail(store: Store): Folder {
        val all = store.defaultFolder.list("*").firstOrNull { f ->
            (f as? IMAPFolder)?.attributes?.any { it.equals("\\All", ignoreCase = true) } == true
        }
        return all ?: store.getFolder("INBOX")
    }

    private fun messageKey(msg: Message, folder: Folder): String =
        msg.getHeader("Message-ID")?.firstOrNull()?.trim()
            ?: "uid:${(folder as? UIDFolder)?.getUID(msg)}:${msg.receivedDate?.time}"

    /** An email's subject, sender, time and body text (whitespace squeezed), as kept on the phone. */
    private data class EmailText(val subject: String, val from: String?, val time: Long, val body: String)

    /** Downloads an email's text. */
    private fun read(msg: Message): EmailText {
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
        if (body.isBlank()) {
            // Say which kind of email this was (structure only, no content) so it can be fixed.
            Log.w(TAG, "no body text in an email from ${from?.substringAfter('@')}: ${structure(msg)}")
        }
        val time = (msg.receivedDate ?: msg.sentDate ?: Date()).time
        return EmailText(msg.subject.orEmpty(), from, time, squeeze(body).take(STORED_BODY_CHARS))
    }

    /**
     * Parses and stores an email's text, and keeps the text so a later pass can read it again
     * without downloading it. Returns true when it added a transaction.
     */
    private suspend fun process(e: EmailText, key: String, refresh: Boolean = false, statementOnly: Boolean = false, reread: Boolean = false): Boolean {
        val from = e.from
        // Alert details are near the top; footers often carry promo text that confuses parsing.
        // Some banks (e.g. DCB) put a long disclaimer first, so keep a fair amount.
        // Some plain-text parts (Axis UPI alerts) start with ~1,500 characters of blank lines: squeeze
        // whitespace first, or the cut keeps none of the alert.
        // Platform order emails list the amount after a long table (Wint Wealth): keep more of them.
        val keep = if (from != null && PLATFORM_SENDERS.any { from.contains(it, ignoreCase = true) }) PLATFORM_BODY_CHARS else BODY_CHARS
        val text = "${e.subject}. ${e.body.take(keep)}"
        val time = e.time
        if (refresh) {
            val updated = repo.refreshEmailText(key, text, from)
            Log.i(TAG, "re-read email ${if (updated) "updated" else "unchanged"} (body ${e.body.length} chars)")
            repo.saveEmailRead(key, e.subject, from, time, e.body)
            return false
        }
        // A card statement is recorded as a bill, never as a transaction.
        if (repo.ingestStatement(text, from, time, key) || statementOnly) {
            repo.saveEmailRead(key, e.subject, from, time, e.body)
            return false
        }
        val added = repo.ingestMessage(text, from, time, Sources.EMAIL, key, ignoreRead = reread)
        // Read once: a later sync (or one resuming after a dropped connection) skips it.
        repo.saveEmailRead(key, e.subject, from, time, e.body)
        return added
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

    companion object {
        private const val HOST = "imap.gmail.com"
        private const val BATCH = 50
        /** Body characters kept for parsing. */
        private const val BODY_CHARS = 1500
        private const val PLATFORM_BODY_CHARS = 4000
        /**
         * Body characters kept on the phone for each email read, so a parser fix can read it again
         * without downloading it. More than the parser uses, in case a later fix needs more.
         */
        internal const val STORED_BODY_CHARS = 8000

        /** Runs of whitespace become one space (some alerts start with ~1,500 blank characters). */
        internal fun squeeze(body: String) = body.replace(WHITESPACE, " ").trim()
        private val WHITESPACE = Regex("\\s+")
        /** How long to wait before each new login after Gmail drops the connection. */
        private val RECONNECT_WAITS_SECONDS = listOf(2L, 5L, 10L, 20L, 30L, 60L)
        /** Bump to make every phone read its whole Gmail window again once. */
        private const val EMAIL_RESCAN_VERSION = 6
        /** Bump to make every account look through its past emails for card statements again. */
        private const val STATEMENT_SCAN_VERSION = 1
        /** Bump to make every account read its past investment platform emails again (2: Paytm Money orders, 3: Paytm Money top-ups, 4-5: CRED card payments). */
        private const val PLATFORM_SCAN_VERSION = 6
        /** Investment platforms (purchases, payouts) and bill-payment apps (card payments) whose emails are records (matched anywhere in From). */
        private val PLATFORM_SENDERS get() = Rules.platformSenders
        private val syncLock = Mutex()
        @Volatile private var lastResult: Result? = null
        @Volatile private var lastFinishedAt = 0L
        /** True while a sync is running in this process. */
        val isSyncing: Boolean get() = syncLock.isLocked

        /** The result of the last sync in this process, or null. */
        val lastSyncResult: Result? get() = lastResult
        private val _progress = MutableStateFlow<Progress?>(null)
        private val queue = MutableStateFlow<Set<String>>(emptySet())
        /** Accounts asked to be synced and not read yet. */
        val queued: StateFlow<Set<String>> = queue.asStateFlow()

        /** Asks the running or next sync to read these accounts. */
        fun request(addresses: Collection<String>) = queue.update { it + addresses }
        /** The running sync's progress (app open, button or background job), or null when idle. */
        val progress: StateFlow<Progress?> = _progress.asStateFlow()

        const val LOGIN_REJECTED =
            "Gmail rejected the login. Check the address, and use an app password (not your normal Gmail password)."

        /** Subject words and sender parts that mark an email as a bank alert (rules.txt in the parser module). */
        private val SUBJECT_WORDS get() = Rules.gmailSubjectWords
        private val SENDER_PARTS get() = Rules.gmailSenderParts

        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#8377;", "₹").replace("&#x20B9;", "₹")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&rsquo;", "'")
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: " " }
            .replace(Regex("(?i)&#x([0-9a-f]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: " " }
            .replace(Regex("\\s+"), " ")
            .trim()

        /**
         * The readable text of an email. Takes the longer of the plain-text and HTML versions (some
         * banks send an empty or stale plain-text part next to the real HTML one), and reads a part's raw
         * bytes when JavaMail can't decode it as a String (unusual charsets).
         */
        internal fun extractText(part: Part): String = when {
            part.isMimeType("text/plain") -> partText(part)
            part.isMimeType("text/html") -> htmlToText(partText(part))
            part.isMimeType("multipart/alternative") -> {
                val mp = part.content as Multipart
                // The longer version (plain text on a tie). A short plain-text part can be a stale
                // template: Amazon Pay's says "has failed" while its HTML (what Gmail shows) says
                // "is successful". Checked on 523 alert emails: no other result changed.
                (0 until mp.count).map { extractText(mp.getBodyPart(it)) }.maxByOrNull { it.length }.orEmpty()
            }
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                (0 until mp.count).joinToString(" ") { extractText(mp.getBodyPart(it)) }.trim()
            }
            // A bank alert sent as a forwarded/attached email.
            part.isMimeType("message/rfc822") -> (part.content as? Part)?.let { extractText(it) }.orEmpty()
            else -> ""
        }

        private fun partText(part: Part): String {
            when (val c = part.content) {
                is String -> return c
                is java.io.InputStream -> {
                    val bytes = c.use { it.readBytes() }
                    val charset = runCatching {
                        javax.mail.internet.ContentType(part.contentType).getParameter("charset")
                            ?.let { java.nio.charset.Charset.forName(it) }
                    }.getOrNull() ?: Charsets.UTF_8
                    return String(bytes, charset)
                }
                else -> return ""
            }
        }

        /** "multipart/alternative[text/plain(0), text/html(5120)]": types and sizes only, for the log. */
        private fun structure(part: Part): String = runCatching {
            if (part.isMimeType("multipart/*")) {
                val mp = part.content as Multipart
                part.contentType.substringBefore(';') + (0 until mp.count).joinToString(", ", "[", "]") { structure(mp.getBodyPart(it)) }
            } else {
                "${part.contentType.substringBefore(';').trim()}(${part.size})"
            }
        }.getOrElse { "? (${it.javaClass.simpleName})" }
    }
}
