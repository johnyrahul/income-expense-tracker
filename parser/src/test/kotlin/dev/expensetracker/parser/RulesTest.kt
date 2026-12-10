package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Test fun everySectionLoads() {
        assertEquals(17, Rules.expense.size)
        assertEquals(5, Rules.income.size)
        assertEquals(20, Rules.banks.size)
        assertEquals(27, Rules.ignore.size)
        assertEquals(listOf("sbiupi"), Rules.upiAppSenders)
        assertEquals(listOf("wintwealth", "paytmmoney", "cred.club"), Rules.platformSenders)
        assertTrue("units allocated" in Rules.gmailSubjectWords)
        assertTrue("scapia" in Rules.gmailSenderParts)
    }

    @Test fun categoriesAreKnownToTheApp() {
        Rules.expense.forEach { assertTrue(it.name, it.name in Categorizer.EXPENSE_CATEGORIES) }
        Rules.income.forEach { assertTrue(it.name, it.name in Categorizer.INCOME_CATEGORIES) }
    }

    @Test fun keywordsAreLowercaseAndNotEmpty() {
        (Rules.expense + Rules.income + Rules.banks).forEach { r ->
            assertTrue(r.name, r.keywords.isNotEmpty())
            r.keywords.forEach { assertEquals("${r.name}: $it", it.lowercase(), it) }
        }
    }

    @Test fun commentsAndSectionsParse() {
        val s = Rules.parse("# c\n[expense: A]\nx, y\n# d\nz\n[ignore]\n\\bfoo, bar\\b\n")
        assertEquals(listOf("expense: A" to listOf("x, y", "z"), "ignore" to listOf("\\bfoo, bar\\b")), s)
    }
}
