package dev.expensetracker.parser

/**
 * Emails from investment platforms and bill-payment apps, which are records of their own (not
 * bank alerts): one place that knows every template. To support a new platform, write its parser
 * and add it to [recognize]; the app then pairs it with the bank's debit by its [PlatformEmail.kind].
 *
 * The templates don't overlap: GoldenOutputTest checks that no message is read by two of them.
 */
sealed interface PlatformEmail {
    /** The fund, bond or broker account the money went to, for naming the row. */
    val name: String
    /** The platform's order or transaction id, when the email gives one. */
    val reference: String?
    /** Money put into an investment (as opposed to a payout or a card bill payment). */
    val isPurchase: Boolean

    /** Wint Wealth bond purchase (SIP instalment or completed order). */
    data class BondPurchase(val purchase: BondPlatformEmails.Purchase) : PlatformEmail {
        override val name get() = purchase.product
        override val reference get() = purchase.orderId
        override val isPurchase get() = true
    }

    /** Wint Wealth interest / principal payout. */
    data class BondPayout(val payout: BondPlatformEmails.Payout) : PlatformEmail {
        override val name get() = payout.product
        override val reference: String? get() = null
        override val isPurchase get() = false
    }

    /** Paytm Money "Order Sent to AMC" / "Your Investments are successful". */
    data class FundOrderEmail(val order: FundOrder) : PlatformEmail {
        override val name get() = order.fund
        override val reference get() = order.reference
        override val isPurchase get() = true
    }

    /** Groww "SIP: Units allocated" / "One-time investment: Units allocated". */
    data class Allotment(val allotment: FundAllotment) : PlatformEmail {
        override val name get() = allotment.fund
        override val reference get() = allotment.orderId
        override val isPurchase get() = true
    }

    /** Paytm Money "Funds Added Successfully" / "Payment to Trading Account Failed". */
    data class TopUp(val topUp: BrokerTopUp) : PlatformEmail {
        override val name get() = topUp.name
        override val reference get() = topUp.reference
        override val isPurchase get() = true
    }

    /** CRED "your credit card bill payment was successful". */
    data class CardPayment(val payment: CardPaymentConfirmation) : PlatformEmail {
        override val name get() = "Card bill paid via CRED"
        override val reference get() = payment.reference
        override val isPurchase get() = false
    }
}

object PlatformEmails {
    /** The platform email [text] is, or null for a bank alert or anything else. */
    fun recognize(text: String): PlatformEmail? =
        BondPlatformEmails.parsePurchase(text)?.let { PlatformEmail.BondPurchase(it) }
            ?: BondPlatformEmails.parsePayout(text)?.let { PlatformEmail.BondPayout(it) }
            ?: FundOrders.parse(text)?.let { PlatformEmail.FundOrderEmail(it) }
            ?: FundAllotments.parse(text)?.let { PlatformEmail.Allotment(it) }
            ?: BrokerTopUps.parse(text)?.let { PlatformEmail.TopUp(it) }
            ?: CardPaymentConfirmations.parse(text)?.let { PlatformEmail.CardPayment(it) }

    /** How many templates read [text] (for the check that they don't overlap). */
    internal fun matchCount(text: String): Int = listOf(
        BondPlatformEmails.parsePurchase(text), BondPlatformEmails.parsePayout(text), FundOrders.parse(text),
        FundAllotments.parse(text), BrokerTopUps.parse(text), CardPaymentConfirmations.parse(text),
    ).count { it != null }

    /** A fund, bond or broker purchase email. */
    fun isPurchase(text: String) = recognize(text)?.isPurchase == true

    /** Any platform email, rather than a bank alert. */
    fun isPlatformEmail(text: String) = recognize(text) != null

    /** The fund or bond a purchase email bought (or the broker account it topped up). */
    fun purchasedName(text: String): String? = recognize(text)?.takeIf { it.isPurchase }?.name

    /** A fund order's or allotment's order id. */
    fun fundOrderId(text: String): String? = when (val e = recognize(text)) {
        is PlatformEmail.FundOrderEmail, is PlatformEmail.Allotment -> e.reference
        else -> null
    }
}
