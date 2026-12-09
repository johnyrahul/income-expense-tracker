package dev.expensetracker.parser

import java.time.LocalDate

/**
 * Everything the parser module says about one message, as plain text. A refactor of the parser
 * must leave this output unchanged for every message in the golden corpus (see [GoldenOutputTest]).
 */
object GoldenSnapshot {
    /** Senders the importer may pass: none, the one known from the text, and a bank's address. */
    private fun senders(text: String) = listOf(null, TransactionParser.knownSenderOf(text), "alerts@hdfcbank.net").distinct()

    private val RECEIVED = LocalDate.of(2026, 12, 1)

    fun of(text: String): String = buildString {
        for (sender in senders(text)) {
            val p = TransactionParser.parse(text, sender)
            appendLine("parse[$sender]=$p")
            if (p != null) appendLine("category[$sender]=${Categorizer.categorize(p, text)} key=${Categorizer.merchantKey(p.merchant)}")
            appendLine("bank[$sender]=${Banks.detect(sender, text)}")
            appendLine("statement[$sender]=${runCatching { StatementParser.parse(text, sender, RECEIVED) }.getOrElse { "error ${it.javaClass.simpleName}" }}")
        }
        appendLine("bondPurchase=${BondPlatformEmails.parsePurchase(text)} bondPayout=${BondPlatformEmails.parsePayout(text)}")
        appendLine("fundOrder=${FundOrders.parse(text)} orderSent=${FundOrders.isOrderSent(text)}")
        appendLine("allotment=${FundAllotments.parse(text)}")
        appendLine("topUp=${BrokerTopUps.parse(text)} paysBroker=${BrokerTopUps.paysBroker(text)}")
        appendLine("cardPayment=${CardPaymentConfirmations.parse(text)}")
        appendLine("notACardBill=${StatementParser.isNotACardBill(text)} platform=${InvestmentPlatforms.of(text)}")
        appendLine("platformEmail=${PlatformEmails.recognize(text)} purchase=${PlatformEmails.isPurchase(text)} name=${PlatformEmails.purchasedName(text)} orderId=${PlatformEmails.fundOrderId(text)}")
        appendLine("stripped=${TransactionParser.stripBoilerplate(text)}")
    }

    /** Sender-only answers, for a fixed list of addresses. */
    val SENDERS = listOf(
        "alerts@hdfcbank.net", "Emailer@hdfcbank.net", "alerts@axisbank.com", "cbssbi.cas@alerts.sbi.co.in",
        "credit_cards@icicibank.com", "alerts@federalbank.co.in", "noreply@scapia.cards", "alerts@yesbank.in",
        "noreply@groww.in", "alerts@paytmmoney.com", "transactions@wintwealth.com", "noreply@cred.club",
        "no-reply@amazonpay.in", "alerts@dcbbank.com", "noreply@airtel.in", "news@swiggy.in", null,
    )

    fun senderFacts(): String = buildString {
        for (s in SENDERS) appendLine("$s likelyBank=${TransactionParser.isLikelyBankSender(s)} upiApp=${Banks.isUpiAppSender(s)} bank=${Banks.detect(s, "")}")
        for (m in listOf("SWIGGY", "Ramesh Kumar", "amazon pay india", "UPI_GOOD SAMARITAN", "", null)) appendLine("key[$m]=${Categorizer.merchantKey(m)}")
    }

    /** Corpus files hold messages separated by lines of "=====". */
    fun split(corpus: String): List<String> = corpus.split("\n=====\n").map { it.trim('\n') }.filter { it.isNotBlank() }

    fun render(messages: List<String>): String = buildString {
        append(senderFacts())
        messages.forEachIndexed { i, m -> append("##### $i\n").append(m).append("\n---\n").append(of(m)) }
    }
}
