package dev.expensetracker.parser

import java.math.BigDecimal

/**
 * Rule-based parser for Indian bank / card / UPI transaction alerts (SMS and email).
 * Runs fully offline. Returns null for anything that is not a completed transaction
 * (OTPs, payment reminders, promotional offers, collect requests, etc).
 */
object TransactionParser {

    private val IGNORE_PATTERNS = listOf(
        Regex("""\botp\b""", RegexOption.IGNORE_CASE),
        Regex("""one[ -]time password""", RegexOption.IGNORE_CASE),
        Regex("""verification code""", RegexOption.IGNORE_CASE),
        Regex("""\bwill be (debited|credited|deducted)""", RegexOption.IGNORE_CASE),
        Regex("""\bis due\b|\bdue (date|on|by)\b|minimum amount due|total amount due|\b(total|min(imum)?)\s+due\b""", RegexOption.IGNORE_CASE),
        Regex("""\bhas requested\b|\bcollect request\b|\brequested money\b|\bpayment request\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpre-?approved\b|\beligible for\b|\bget (up ?to )?(rs\.?|inr|₹)""", RegexOption.IGNORE_CASE),
        Regex("""\b(declined|failed|unsuccessful|dishonou?red|bounced|reversed? request)\b""", RegexOption.IGNORE_CASE),
        // Mandate set-ups, and Axis's "NACH debit ... with UMRN ... processed" note that duplicates its
        // separate "Debit INR ... ACH-DR-<payee>" alert for the same debit.
        Regex("""\bmandate\b.{0,30}\b(set ?up|created|registered|registration)\b|\bumrn\b""", RegexOption.IGNORE_CASE),
        Regex("""\bearned you\b.{0,40}\brewards?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bepfo\b|\bprovident fund\b|\bpf (balance|passbook|contribution)\b|\bpassbook balance\b|\bsurya ghar\b""", RegexOption.IGNORE_CASE),
        // Merchant wallet cashback ("Rs. 8.12 added to Zomato Money"): not a bank or card transaction.
        Regex("""\badded to (your )?[A-Za-z]+ (money|wallet|cash|credits|coins|points)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(loan|card) application\b|\bapplication (no|number|id|ref)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bbill (generated|statement)\b|\bstatement (is|has been) generated\b|\bbill\b.{0,80}\bhas been generated\b""", RegexOption.IGNORE_CASE),
        // Newsletter-style notice of a charge that the bank also reports as a debit alert.
        Regex("""\bnon-maintenance charges\b""", RegexOption.IGNORE_CASE),
        // Card loan offers ("Loan Facility Reminder. Rs. 294000 loan option available").
        Regex("""\bloan (facility|option|benefit|offer)\b|\bloan amount of\b.{0,60}\bavailable\b""", RegexOption.IGNORE_CASE),
        // Promos ("zero processing fee ... ₹399 saved"), milestone vouchers and gift cards.
        Regex("""\b(zero|0) processing fee\b|\bprocessing fee is on us\b|\bgift (voucher|card|code)\b|\bmilestone\b""", RegexOption.IGNORE_CASE),
        // Spend-target offers ("Enjoy bonus 4000 YES Rewardz on spending minimum of INR 82000 using your Card").
        Regex("""\bspending (a )?minimum of\b|\bminimum spends? of\b|\bspend and unlock\b|\bunlock (a )?bonus\b""", RegexOption.IGNORE_CASE),
        // "We have converted the purchase ... into EMIs": the purchase was already reported.
        Regex("""\bconverted\b.{0,100}\binto (equated monthly|emi)|\bemi on card\b""", RegexOption.IGNORE_CASE),
        // Loan overdue / demand notices.
        Regex("""\birregular by\b|\bpenal charges\b|\bloan account no\b""", RegexOption.IGNORE_CASE),
        // An insurer's premium receipt; the payment itself comes as a bank or card alert.
        Regex("""\bpayment received from customer\b|\bthank you for making the premium payment\b""", RegexOption.IGNORE_CASE),
    )

    // Verb forms only, so "credit card" / "debit card" don't count as a direction.
    private val DEBIT_WORDS = Regex(
        """\b(debited|debit of|spent|withdrawn|withdrawal|sent|paid|purchase[d]?|deducted|charged|transferred to|txn of|debit\s+(?:of\s+)?(?:inr|rs\.?|₹)|nach-?\s*dr|ach-?\s*dr|payment of .{0,40}? (made|done)|processed your payment of|made a transaction|your payment on .{0,40}? using your|used for a transaction of)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CREDIT_WORDS = Regex(
        """\b(credited|received|deposited|refund(ed)?|added to|cashback of|reversed|recharged with)\b""",
        RegexOption.IGNORE_CASE,
    )

    private const val NUM = """(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)"""
    private val CURRENCY_AMOUNT = Regex("""(?:rs\.?|inr|₹)\s*:?\s*$NUM""", RegexOption.IGNORE_CASE)
    private val VERB_AMOUNT = Regex(
        """(?:debited|credited|withdrawn|spent|paid|sent)\s+(?:by|for|with|of)?\s*$NUM""",
        RegexOption.IGNORE_CASE,
    )
    private val BALANCE_CONTEXT = Regex("""(bal(ance)?|limit|lmt|avl|available)[^0-9]{0,20}$""", RegexOption.IGNORE_CASE)
    private val BALANCE = Regex(
        """(?:avl\.?\s*bal(?:ance)?|available\s+bal(?:ance)?|a/c\s+bal(?:ance)?|bal(?:ance)?)\s*(?:is|:|-)?\s*(?:rs\.?|inr|₹)?\s*:?\s*$NUM""",
        RegexOption.IGNORE_CASE,
    )
    private val ACCOUNT = Regex(
        """(?:a/?c|acct|account|card)(?:\s*(?:no\.?|number))?(?:\s*ending(?:\s*(?:with|in))?)?\s*[:.\-]?\s*(?:(?:[x*#]+|\.{2,})\s*(\d{3,6})|(\d{4,6}))(?![\d/])""",
        RegexOption.IGNORE_CASE,
    )
    // A masked number ("XX567", "**1234"); ICICI masks all but the last 3 digits.
    // "4315 XXXX XXXX 1234" / "4315XXXXXXXX1234": a full masked card number, the last group is the card.
    private val FULL_MASKED_CARD = Regex("""(?<!\d)\d{4}\s*[xX*]{4}\s*[xX*]{4}\s*(\d{4})(?!\d)""")
    private val ACCOUNT_FALLBACK = Regex("""(?<![A-Za-z0-9])[xX*]{2,}(\d{3,6})(?![\d/])""")

    // "Not you? SMS NO 2662 to ..." / "SMS BLKCC 1662 to ...": the block code is the account/card number.
    private val SMS_BLOCK_NUMBER = Regex("""\bsms\s+(?:no|block|blkcc|blkdc|blk)\s+(\d{3,4})\s+to\b""", RegexOption.IGNORE_CASE)

    /** Mutual fund / SIP confirmations: an investment, not tied to a bank account in the message. */
    private val MUTUAL_FUND = Regex("""\bsip\b.{0,40}\b(purchase|instal+ment)|\bfolio\b|\bmutual fund\b|\bunits allotted\b""", RegexOption.IGNORE_CASE)
    private val FUND_NAME = Regex("""\b(?:under|in|of)\s+([A-Za-z0-9&' \-]{3,60}?\bfund)\b""", RegexOption.IGNORE_CASE)

    /** "...has been credited to <payee>" / "credited to VPA x@y": money the user sent, not received. */
    private val CREDITED_TO_OTHER = Regex(
        """\bcredited to\s+(?!(?:your|ur|you|a/?c|acct|account|card)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val SENT_CONTEXT = Regex("""\bmoney transfer\b|\btransfer(red)? to\b|\bsent\b|\bpaid\b""", RegexOption.IGNORE_CASE)
    private val YOUR_ACCOUNT_CREDITED = Regex("""\b(your|ur)\s+(a/?c|acct|account|card)\b.{0,30}\bcredited\b|\bcredited to (your|ur)\b|\b(a/?c|acct|account)\s*(no\.?)?\s*[x*]*\d{3,6}\s*(is|has been)?\s*-?\s*credited""", RegexOption.IGNORE_CASE)
    private val DEBIT_CARD = Regex("""\bdebit\s*card\b|\bdc\s*(no|ending|x)""", RegexOption.IGNORE_CASE)
    private val BANK_ACCOUNT_WORD = Regex("""\b(a/?c|acct|account)\b""", RegexOption.IGNORE_CASE)
    private val CARD_WORD = Regex("""\bcard\b""", RegexOption.IGNORE_CASE)
    private val REFERENCE = Regex(
        """(?:upi\s*ref(?:\s*no)?|ref(?:erence)?\s*(?:no|number|id)?|rrn|txn\s*(?:id|no)|transaction\s*id|utr|imps\s*ref)\s*[:.#-]?\s*([A-Za-z0-9]{6,})""",
        RegexOption.IGNORE_CASE,
    )
    // "UPI/P2A/433812345678/RAMESH KUMAR Not you?...": the name may have spaces.
    private val UPI_PATH = Regex(
        """UPI/(?:P2[AM]|CR|DR)?/?\d{6,}/([A-Za-z0-9&'@_.\- ]+?)(?=\s+(?:not\s+you|avl|avbl|bal|ref|on|whatsapp|axis|if)\b|\s*[/,]|\.(?:\s|$)|\s*$)""",
        RegexOption.IGNORE_CASE,
    )
    private val CREDIT_CARD = Regex("""\bcredit\s*card\b|\bcc\s*(no|ending|x)|\bavl\.?\s*(credit\s*)?(lmt|limit)\b|\bavailable\s+(credit\s+)?limit\b""", RegexOption.IGNORE_CASE)
    private val CARD_BILL = Regex(
        """(credit\s*card|\bcard)\s*(bill|payment|dues)|payment\s.{0,40}?(received|credited).{0,40}?card|towards\s.{0,30}?credit\s*card|\bcc\s*(bill|payment)|bbps.{0,30}credit\s*card""",
        RegexOption.IGNORE_CASE,
    )
    private val VPA = Regex("""\b([a-zA-Z0-9.\-_]{2,}@[a-zA-Z]{2,})\b""")

    // Words after which the merchant/payee name ends.
    private const val STOP = """(?=\s+(?:on|dt|ref(?:no)?|refno|upi|via|using|avl|avbl|not|if|from|thru|through|with|dated|at|bal|info|call|sms|txn|transaction|is|has|clear|for|-)\b|\s*[.;(,]\s|\s*[;(]|\s*\.$|$)"""
    // "Transferred to Mrs. ANITA KUMAR": the title is not the name.
    private const val TITLE = """(?:(?:mrs?|ms|miss|dr|shri|smt|kum)\.?\s+)?"""
    private val DEBIT_PAYEE = listOf(
        // Scapia: "... Amount ₹150.00 Merchant Nair Store You can view ..." / "... Merchant Swiggy Not you?".
        // "... Merchant Dindigul Thalappakatti Seelanaikenpatti Sa02 What’s more? You can convert this spend into an EMI".
        Regex("""\bamount\s*(?:rs\.?|inr|₹)\s*[\d,.]+\s+merchant\s*:?\s+([A-Za-z0-9][A-Za-z0-9&'.@_*+\- ]{1,60}?)\s*(?:\b(?:you can view|not you|rewards earned|what[’']?s more|you can convert|convert to emi)\b|$)""", RegexOption.IGNORE_CASE),
        // HDFC UPI email: "towards VPA *********1234@sib (ACME TRADERS) on 08-12-26": the name in brackets.
        Regex("""\btowards\s+vpa\s+\S+\s*\(([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\)""", RegexOption.IGNORE_CASE),
        // Axis card email: "Merchant Name: DREAMPLUG T Axis Bank Credit Card No. XX1234".
        Regex("""\bmerchant name\s*:?\s+([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\s+(?:[A-Za-z]+ bank (?:credit|debit) card|card no|date)\b""", RegexOption.IGNORE_CASE),
        // RuPay card on UPI: "spent on YES BANK Card X1662 @UPI_C M MEDICALS 27-07-2026 05:23:50 pm".
        Regex("""@upi_([A-Za-z0-9][A-Za-z0-9&' .\-]{1,50}?)\s+\d{1,2}[-/]\d{1,2}[-/]\d{2,4}""", RegexOption.IGNORE_CASE),
        // "ACH-DR-BD-BSE Limited-TXVN": payee, then a short reference code.
        Regex("""\bn?ach-?\s*dr-\s*([A-Za-z][A-Za-z0-9&' .\-]{1,50}?)(?:-[A-Za-z0-9]{2,8})?(?=\s+(?:whatsapp|not you|avl|bal)\b|\.\s|\s*$)""", RegexOption.IGNORE_CASE),
        // HDFC email: "added to ACH D- LIC OF INDIA-3172194121126 account".
        Regex("""\bach\s*d-\s*([A-Za-z][A-Za-z&' .]{1,40}?)\s*-\s*\d""", RegexOption.IGNORE_CASE),
        // HDFC card email: "debited from your HDFC Bank Credit Card ending 1234 towards FLIPKART on 08 Oct".
        Regex("""\btowards\s+([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)(?:,|\s+on\s+\d)""", RegexOption.IGNORE_CASE),
        Regex("""\bat\s+([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:to|towards|trf to|transfer to|paid to|sent to)\s+(?:vpa\s+)?$TITLE([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex(""";\s*([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\s+credited""", RegexOption.IGNORE_CASE),
        Regex("""\binfo[:\s]+([A-Za-z0-9][A-Za-z0-9&'.@_\-/ ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
    )
    private val CREDIT_PAYER = listOf(
        Regex("""\b(?:from|by)\s+(?:vpa\s+)?$TITLE([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)$STOP""", RegexOption.IGNORE_CASE),
        Regex(""";\s*([A-Za-z0-9][A-Za-z0-9&'.@_\- ]{1,40}?)\s+debited""", RegexOption.IGNORE_CASE),
    )
    private val NOT_A_NAME = Regex(
        """^(upi/.*|inform you\b.*|check your\b.*|your\b.*|their\b.*|avoid\b.*|by clicking\b.*|mrs?|ms|miss|customer|your|ur|the|a/?c|acct|account|card|bank|rs\.?|inr|upi|vpa|neft|imps|rtgs|you|xx\w*|\d+|.*\b(a/?c|acct|account)\b.*|(net ?banking|mobile ?banking|debit card|credit card).*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * @param sender SMS sender id (e.g. "VM-HDFCBK") or email From address, used to identify the bank.
     */
    /** Payment apps (CRED) repeat what the bank and the card already reported. */
    private val PAYMENT_APP_SENDER = Regex("""(?:^|-)(cred\w*)(?:-|$)|@cred\.club$""", RegexOption.IGNORE_CASE)

    /** Senders that never report the user's own money moving (EPFO passbook updates). */
    private val NON_TRANSACTION_SENDER = Regex("""(?:^|-)(epfo\w*)(?:-|$)""", RegexOption.IGNORE_CASE)

    /** DCB's email preamble, which comes before the alert itself. */
    private val EMAIL_DISCLAIMER = Regex("""email disclaimer, please note!.*?without prior information\.?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Footers such as "Please do not share your ... Card number/CVV/OTP with anyone": the word OTP
     * there would get a real alert ignored as an OTP message.
     */
    private val SECURITY_ADVICE = Regex(
        """\b(?:please\s+)?(?:do\s+not|don'?t|never)\s+(?:share|disclose|reveal)\b[^.]{0,200}""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * An email's footer, from its usual first line to the end. Its "Internet Banking",
     * "Credit/Debit Card" and "CVV/OTP" would otherwise pass for the payment's mode, account kind
     * or an OTP message.
     */
    private val FOOTER = Regex(
        """[*\s]*(?:this is a system[- ]generated (?:communication|e-?mail|message)|reach us at\s*:|this e-?mail is confidential|for clarifications?,? please (?:contact|call|email|write)|if this transaction was not (?:initiated|done|made) by you|in case you have not (?:done|made|initiated) this transaction|this is an auto-?generated (?:e-?mail|message)|the above limits are|\*the information above includes|always open to help you|if you did not authori[sz]e this transaction|we'?re here to support you|want to convert this (?:spend|transaction|purchase) into (?:an )?emi|what[’']?s more\?\s*you can convert this|you can convert this (?:spend|transaction|purchase) into (?:an )?emi|\bp\.\s?s\.\s).*""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /**
     * The alert without links, disclaimers, footers and security advice, which hold numbers and
     * words that look like amounts, directions or modes ("...the nearest ATM or branch").
     */
    private val UNICODE_SPACE = Regex("""[\u00a0\u2000-\u200b\u202f\u205f\u3000\ufeff]""")

    fun stripBoilerplate(rawText: String): String = rawText
        // Unicode spaces (Scapia puts hair spaces around "₹150.00") count as spaces.
        .replace(UNICODE_SPACE, " ")
        .replace(Regex("""https?://\S+"""), " ")
        .replace(EMAIL_DISCLAIMER, " ")
        .replace(FOOTER, " ")
        .replace(SECURITY_ADVICE, " ")
        .replace(Regex("""\s+"""), " ").trim()

    const val AMAZON_PAY = "Amazon Pay"
    private val AMAZON_PAY_SENDER = Regex("""@amazonpay\.in$""", RegexOption.IGNORE_CASE)
    private val BILL_PAID = Regex("""\bbill payment of .{1,40}? is successful\b""", RegexOption.IGNORE_CASE)
    /** "Your payment of ₹ 385.22 to Zomato Limited was successful" / "Your payment to Zomato Limited is Approved. Amount: ₹385.22". */
    private val PAYMENT_TO = Regex(
        """\byour payment of\s*(?:rs\.?|inr|₹)\s*$NUM\s+to\s+(.{2,60}?)\s+(?:was|is)\s+(?:successful|approved)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PAID_AMOUNT = Regex("""\bpaid amount\s*(?:rs\.?|inr|₹)\s*$NUM""", RegexOption.IGNORE_CASE)
    private val PAID_TO = Regex("""\bpaid to\s+(.{2,60}?)\s+payment details\b""", RegexOption.IGNORE_CASE)
    private val BBPS_REF = Regex("""\bbharat connect reference number\s*([A-Za-z0-9]{6,})""", RegexOption.IGNORE_CASE)

    /**
     * Amazon Pay's receipts: "Your bill payment of Electricity is successful" (its HTML copy; the
     * plain-text copy can wrongly say the payment failed) and "Your payment of ₹ 385.22 to Zomato
     * Limited was successful". Reminders and failures aren't payments.
     */
    private fun parseAmazonPayBill(rawText: String): ParsedTransaction? {
        val text = rawText.replace(Regex("""\s+"""), " ")
        PAYMENT_TO.find(text)?.let { m ->
            val amount = toPaise(m.groupValues[1])?.takeIf { it > 0 } ?: return null
            return amazonPayReceipt(amount, m.groupValues[2].trim(), null)
        }
        if (!BILL_PAID.containsMatchIn(text)) return null
        val amount = PAID_AMOUNT.find(text)?.groupValues?.get(1)?.let(::toPaise)?.takeIf { it > 0 } ?: return null
        return amazonPayReceipt(amount, PAID_TO.find(text)?.groupValues?.get(1)?.trim(), BBPS_REF.find(text)?.groupValues?.get(1))
    }

    private fun amazonPayReceipt(amount: Long, payee: String?, reference: String?) =
        ParsedTransaction(
            amountPaise = amount,
            type = TxnType.DEBIT,
            merchant = payee,
            accountLast4 = null,
            accountKind = AccountKind.WALLET,
            bank = AMAZON_PAY,
            mode = PaymentMode.OTHER,
            balancePaise = null,
            reference = reference,
            isAppReceipt = true,
        )

    /**
     * The sender of a stored email whose sender wasn't kept, when only one sender writes like it:
     * Amazon Pay's and CRED's receipts are read by who sent them (see [parse]).
     */
    fun knownSenderOf(rawText: String): String? = when {
        Regex("""\bamazon pay\b""", RegexOption.IGNORE_CASE).containsMatchIn(rawText) &&
            (BILL_PAID.containsMatchIn(rawText) || PAYMENT_TO.containsMatchIn(rawText)) -> "no-reply@amazonpay.in"
        Regex("""\bcred (protect|coins)\b|\bcredit card payment was successful in [\d.]+ seconds\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(rawText) -> "protect@cred.club"
        else -> null
    }

    fun parse(rawText: String, sender: String? = null): ParsedTransaction? {
        if (sender != null && PAYMENT_APP_SENDER.containsMatchIn(sender)) return null
        if (sender != null && NON_TRANSACTION_SENDER.containsMatchIn(sender)) return null
        if (sender != null && AMAZON_PAY_SENDER.containsMatchIn(sender)) return parseAmazonPayBill(rawText)
        val text = stripBoilerplate(rawText)
        if (text.isEmpty()) return null
        if (IGNORE_PATTERNS.any { it.containsMatchIn(text) }) return null

        val debitAt = DEBIT_WORDS.find(text)?.range?.first
        val creditAt = CREDIT_WORDS.find(text)?.range?.first
        val isFund = MUTUAL_FUND.containsMatchIn(text)
        var type = when {
            isFund -> TxnType.DEBIT
            debitAt == null && creditAt == null -> return null
            creditAt == null -> TxnType.DEBIT
            debitAt == null -> TxnType.CREDIT
            debitAt <= creditAt -> TxnType.DEBIT
            else -> TxnType.CREDIT
        }
        // "NEFT money transfer ... has been credited to <payee>": the user paid someone.
        if (type == TxnType.CREDIT && CREDITED_TO_OTHER.containsMatchIn(text) &&
            SENT_CONTEXT.containsMatchIn(text) && !YOUR_ACCOUNT_CREDITED.containsMatchIn(text)
        ) {
            type = TxnType.DEBIT
        }

        val amount = findAmount(text) ?: return null
        if (amount <= 0) return null
        val isBillPayment = CARD_BILL.containsMatchIn(text)

        // A fund house's own confirmation: the bank already reported the debit, so skip it.
        if (isFund && findAccountNumber(text) == null) return null
        if (isFund) {
            return ParsedTransaction(
                amountPaise = amount,
                type = TxnType.DEBIT,
                merchant = FUND_NAME.find(text)?.groupValues?.get(1)?.trim() ?: "Mutual fund",
                accountLast4 = findAccountNumber(text),
                accountKind = AccountKind.BANK,
                bank = Banks.detect(sender, text),
                mode = PaymentMode.OTHER,
                balancePaise = null,
                isCardBillPayment = false,
                reference = null,
                isInvestment = true,
            )
        }

        return ParsedTransaction(
            amountPaise = amount,
            type = type,
            merchant = findCounterparty(text, type),
            accountLast4 = findAccountNumber(text),
            accountKind = accountKind(text, type, isBillPayment),
            bank = Banks.detect(sender, text),
            mode = findMode(text),
            balancePaise = BALANCE.find(text)?.groupValues?.get(1)?.let(::toPaise),
            isCardBillPayment = isBillPayment,
            reference = REFERENCE.find(text)?.groupValues?.get(1)?.takeIf { it.any(Char::isDigit) },
        )
    }

    /** Numbers that look like masked accounts but aren't: phone numbers, fund folios. */
    private val NOT_ACCOUNT_NUMBER = Regex(
        """\b(?:mobile|phone|mob)\s*(?:no\.?|number)?\s*(?:ending\s*(?:with|in)?)?\s*[:.]?\s*[x*#]*\d+|\bfolio\s*(?:no\.?|number)?\s*[:.]?\s*[x*\d/]+""",
        RegexOption.IGNORE_CASE,
    )
    // FASTag: "Tag 3XXX3320" names the tag, one per vehicle.
    private val TAG_NUMBER = Regex("""\btag\s*(?:no\.?|id|number)?\s*[:.]?\s*[0-9xX*]*?(\d{4})\b""", RegexOption.IGNORE_CASE)

    private fun findAccountNumber(rawText: String): String? {
        val text = NOT_ACCOUNT_NUMBER.replace(rawText, " ")
        if (FASTAG.containsMatchIn(text)) TAG_NUMBER.find(text)?.let { return it.groupValues[1] }
        FULL_MASKED_CARD.find(text)?.let { return it.groupValues[1] }
        ACCOUNT.find(text)?.let { m -> return (m.groups[1] ?: m.groups[2])!!.value.takeLast(4) }
        ACCOUNT_FALLBACK.find(text)?.let { return it.groupValues[1].takeLast(4) }
        return SMS_BLOCK_NUMBER.find(text)?.groupValues?.get(1)
    }

    // Toll alerts may not say "FASTag": "toll paid from IDFC FIRST Bank Tag 3XXX3320".
    private val FASTAG = Regex("""\bfastag\b|\btoll\b.{0,80}\btag\b|\btag\b.{0,80}\btoll\b""", RegexOption.IGNORE_CASE)

    private fun accountKind(text: String, type: TxnType, isBillPayment: Boolean): AccountKind = when {
        // The FASTag issuer's own alerts (tolls, recharges): a prepaid wallet, not a bank account.
        FASTAG.containsMatchIn(text) && !BANK_ACCOUNT_WORD.containsMatchIn(text) && !CARD_WORD.containsMatchIn(text) -> AccountKind.WALLET
        // Bank account paying a card bill: the account is the bank, not the card.
        isBillPayment && type == TxnType.DEBIT -> AccountKind.BANK
        isBillPayment && type == TxnType.CREDIT -> AccountKind.CREDIT_CARD
        CREDIT_CARD.containsMatchIn(text) -> AccountKind.CREDIT_CARD
        DEBIT_CARD.containsMatchIn(text) -> AccountKind.BANK
        // "spent on HDFC Bank Card x1537": a card with no bank account mentioned is a credit card.
        CARD_WORD.containsMatchIn(text) && !BANK_ACCOUNT_WORD.containsMatchIn(text) -> AccountKind.CREDIT_CARD
        else -> AccountKind.BANK
    }

    private fun findAmount(text: String): Long? {
        for (m in CURRENCY_AMOUNT.findAll(text)) {
            val before = text.substring(maxOf(0, m.range.first - 25), m.range.first)
            if (BALANCE_CONTEXT.containsMatchIn(before)) continue
            toPaise(m.groupValues[1])?.let { return it }
        }
        return VERB_AMOUNT.find(text)?.groupValues?.get(1)?.let(::toPaise)
    }

    private fun findCounterparty(text: String, type: TxnType): String? {
        UPI_PATH.find(text)?.groupValues?.get(1)?.let { clean(it) }?.let { return it }
        val patterns = if (type == TxnType.DEBIT) DEBIT_PAYEE else CREDIT_PAYER
        for (p in patterns) {
            for (m in p.findAll(text)) {
                clean(m.groupValues[1])?.let { return it }
            }
        }
        return VPA.find(text)?.groupValues?.get(1)
    }

    private fun clean(raw: String): String? {
        val s = raw.trim().trimEnd('.', '-', ',', ' ')
            .replace(Regex("""^(vpa|mr\.?|ms\.?|mrs\.?|miss\.?)\s+""", RegexOption.IGNORE_CASE), "")
            // Yes Bank card spends on UPI: "at UPI_GOOD SAMARITAN MED".
            .replace(Regex("""^@?upi_""", RegexOption.IGNORE_CASE), "")
        if (s.length < 2) return null
        if (NOT_A_NAME.matches(s)) return null
        return s
    }

    private fun findMode(text: String): PaymentMode {
        // HDFC's footer "does not include uncleared cheque amount" is not a cheque payment.
        val t = text.lowercase().replace(Regex("""uncleared che\w*"""), " ")
        return when {
            "upi" in t || "vpa" in t -> PaymentMode.UPI
            "atm" in t || "cash withdrawal" in t || "withdrawn" in t -> PaymentMode.ATM
            Regex("""\bimps\b""").containsMatchIn(t) -> PaymentMode.IMPS
            Regex("""\bneft\b""").containsMatchIn(t) -> PaymentMode.NEFT
            Regex("""\brtgs\b""").containsMatchIn(t) -> PaymentMode.RTGS
            "card" in t -> PaymentMode.CARD
            "net banking" in t || "netbanking" in t -> PaymentMode.NET_BANKING
            Regex("""\bche?que\b|\bchq\b""").containsMatchIn(t) -> PaymentMode.CHEQUE
            else -> PaymentMode.OTHER
        }
    }

    internal fun toPaise(s: String): Long? = try {
        BigDecimal(s.replace(",", "")).movePointRight(2).toLong()
    } catch (_: NumberFormatException) {
        null
    }

    /**
     * Heuristic for SMS senders. Indian banks send from DLT headers like "AD-HDFCBK" or "VM-ICICIT-S";
     * ordinary phone numbers are personal chats and are skipped.
     */
    fun isLikelyBankSender(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        val digits = address.count { it.isDigit() }
        if (digits >= 10 && address.all { it.isDigit() || it in "+ -()" }) return false
        return true
    }
}
