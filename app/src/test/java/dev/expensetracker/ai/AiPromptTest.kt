package dev.expensetracker.ai

import dev.expensetracker.data.AiVerdicts
import dev.expensetracker.data.Sources
import dev.expensetracker.data.Txn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPromptTest {
    private val categories = listOf("Food & Dining", "Shopping", "Fuel", "Other")

    private fun txn(paise: Long, income: Boolean, review: Boolean = false) = Txn(
        amountPaise = paise, isIncome = income, timestamp = 0, merchant = "X", category = "Other",
        needsReview = review, accountId = null, mode = "UPI", source = Sources.EMAIL, sourceKey = "k",
        rawText = "Congratulations! You are eligible for a pre-approved loan of Rs 5,00,000.",
    )

    @Test fun readsThePlainAnswer() {
        val a = AiPrompt.parse("VERDICT: OFFER\nCATEGORY: Other\nREASON: It is a loan offer.", categories, "Shopping")
        assertEquals(AiVerdicts.OFFER, a.verdict)
        assertEquals("Other", a.category)
        assertEquals("It is a loan offer", a.reason)
    }

    @Test fun toleratesMarkdownAndCase() {
        val a = AiPrompt.parse("Sure!\n**Verdict:** real\n- **Category:** food & dining\n**Reason:** Paid at a restaurant.", categories, "Other")
        assertEquals(AiVerdicts.REAL, a.verdict)
        assertEquals("Food & Dining", a.category)
        assertEquals("Paid at a restaurant", a.reason)
    }

    @Test fun unknownCategoryOrSameCategoryIsNoSuggestion() {
        assertNull(AiPrompt.parse("VERDICT: REAL\nCATEGORY: Travel\nREASON: x", categories, "Other").category)
        assertNull(AiPrompt.parse("VERDICT: REAL\nCATEGORY: Fuel\nREASON: x", categories, "Fuel").category)
    }

    @Test fun garbageIsUnsure() {
        val a = AiPrompt.parse("I cannot help with that.", categories, "Other")
        assertEquals(AiVerdicts.UNSURE, a.verdict)
        assertNull(a.category)
    }

    @Test fun whichTransactionsAreChecked() {
        assertTrue(AiPrompt.needsRealCheck(txn(100_00, income = true)))
        assertTrue(AiPrompt.needsRealCheck(txn(30_000_00, income = false)))
        assertFalse(AiPrompt.needsRealCheck(txn(25_000_00, income = false)))
        assertTrue(AiPrompt.needsCategoryCheck(txn(100_00, income = false, review = true)))
        assertFalse(AiPrompt.needsCategoryCheck(txn(100_00, income = false)))
    }

    @Test fun promptListsCategoriesAndCutsLongEmails() {
        val long = txn(100_00, income = true).copy(rawText = "word ".repeat(5_000))
        val p = AiPrompt.prompt(long, categories, "₹100")
        assertTrue(p.contains("Food & Dining, Shopping, Fuel, Other"))
        assertTrue(p.length < AiPrompt.MAX_EMAIL_CHARS + 2_000)
    }

    // A friend paying back money by UPI (anonymised from a real alert the AI called an offer).
    private val repayment = "You have received a credit in your account. Dear Customer, Rs.1000.00 has been credited to " +
        "your account **1234 by VPA friend42@okaxis A FRIEND on 12-12-26. Your UPI transaction reference number is " +
        "634512345678. Thank you for banking with HDFC Bank."
    private val refund = "Rs.499.00 refund from AMAZON credited to your A/c XX1234 on 05-12-26. Ref No 512345678901. Avl Bal Rs.12,345.00"
    private val sent = "Sent Rs.250.00 From HDFC Bank A/C *1234 To RAMESH K On 03/12/26 Ref 433812345602 Not You? Call 18002586161"
    private val loanPitch = "Congratulations! You are eligible for a pre-approved loan of Rs 5,00,000 credited to your account **1234 instantly. Apply now."
    private val limitPitch = "Good news! Get up to Rs.50,000 cashback on your HDFC card ending 1234. Offer valid till 31 Dec."
    private val emiReminder = "Your EMI of Rs.12,000 will be debited from your A/c XX1234 on 05-01-27. Please keep sufficient balance."

    @Test fun repaymentFromAPersonIsARealAlert() {
        assertTrue(AiPrompt.looksLikeCompletedAlert(repayment))
        assertTrue(AiPrompt.looksLikeCompletedAlert(refund))
        assertTrue(AiPrompt.looksLikeCompletedAlert(sent))
    }

    @Test fun offersAndRemindersAreNotAlerts() {
        assertFalse(AiPrompt.looksLikeCompletedAlert(loanPitch))
        assertFalse(AiPrompt.looksLikeCompletedAlert(limitPitch))
        assertFalse(AiPrompt.looksLikeCompletedAlert(emiReminder))
        assertFalse(AiPrompt.looksLikeCompletedAlert(txn(100_00, income = true).rawText))
    }

    @Test fun modelCallingARepaymentAnOfferIsOverruled() {
        val t = txn(1_000_00, income = true).copy(merchant = "friend42@okaxis", category = "Paid back", rawText = repayment)
        val a = AiPrompt.answerFor(t, "VERDICT: OFFER\nCATEGORY: Other\nREASON: The sender is an external entity, suggesting a pitch.", categories)
        assertEquals(AiVerdicts.REAL, a.verdict)
    }

    @Test fun modelStillCatchesRealOffers() {
        val t = txn(5_00_000_00, income = true).copy(rawText = loanPitch)
        assertEquals(AiVerdicts.OFFER, AiPrompt.answerFor(t, "VERDICT: OFFER\nCATEGORY: Other\nREASON: Loan offer.", categories).verdict)
        val r = txn(12_000_00, income = false).copy(rawText = emiReminder)
        assertEquals(AiVerdicts.OFFER, AiPrompt.answerFor(r, "VERDICT: OFFER\nCATEGORY: Other\nREASON: Reminder.", categories).verdict)
    }

    @Test fun promptSaysPeopleAndUpiIdsAreNormal() {
        val p = AiPrompt.prompt(txn(1_000_00, income = true).copy(rawText = repayment), categories, "₹1,000")
        assertTrue(p.contains("NOT a sign of an offer"))
        assertTrue(p.contains("UNSURE, not OFFER"))
    }
}
