package dev.expensetracker.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceEntriesTest {
    private val categories = listOf("Food & Dining", "Groceries", "Transport", "Other")
    private val spoken = "200 for vegetables and 50 for auto"

    @Test fun readsModelLines() {
        val e = VoiceEntries.parse("200 | Groceries | vegetables\n- 50 | transport | auto", spoken, categories)
        assertEquals(listOf(VoiceEntry(200_00, "Groceries", "vegetables"), VoiceEntry(50_00, "Transport", "auto")), e)
    }

    @Test fun dropsAmountsThatWereNotSaid() {
        val e = VoiceEntries.parse("200 | Groceries | vegetables\n500 | Other | made up", spoken, categories)
        assertEquals(1, e.size)
    }

    @Test fun unknownCategoryIsOther() {
        assertEquals("Other", VoiceEntries.parse("50 | Cab rides | auto", spoken, categories).single().category)
    }

    @Test fun fallbackWithoutModel() {
        assertEquals(
            listOf(VoiceEntry(200_00, "Other", "vegetables"), VoiceEntry(50_00, "Other", "auto")),
            VoiceEntries.fallback(spoken),
        )
    }
}
