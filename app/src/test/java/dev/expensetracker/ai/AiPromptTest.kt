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
}
