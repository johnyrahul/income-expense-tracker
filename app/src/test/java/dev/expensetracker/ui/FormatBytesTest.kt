package dev.expensetracker.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatBytesTest {
    @Test fun sizes() {
        assertEquals("1.23 GB", formatBytes(1_234_000_000))
        assertEquals("350 MB", formatBytes(350_000_000))
        assertEquals("12 KB", formatBytes(12_000))
    }
}
