package dev.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CsvCodecTest {
    private val sample = CsvRecord(
        dateTime = LocalDateTime.of(2026, 12, 3, 10, 15, 0),
        type = TxnType.DEBIT,
        amountPaise = 123456,
        category = "Food & Dining",
        merchant = "Swiggy, \"Koramangala\"",
        accountName = "HDFC ••1234",
        accountKind = "BANK",
        bank = "HDFC",
        accountLast4 = "1234",
        mode = "UPI",
        source = "SMS",
        needsReview = true,
        note = "dinner\nwith team",
        reference = "433812345678",
        sourceKey = "sms:1:2",
        rawText = "Sent Rs.1,234.56 to SWIGGY",
    )

    @Test fun roundTrip() {
        val sb = StringBuilder()
        CsvCodec.write(listOf(sample, sample.copy(type = TxnType.CREDIT, amountPaise = 5, note = "")), sb)
        val result = CsvCodec.read(sb.toString())
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf(sample, sample.copy(type = TxnType.CREDIT, amountPaise = 5, note = "")), result.records)
    }

    @Test fun amountIsWrittenInRupees() {
        val sb = StringBuilder()
        CsvCodec.write(listOf(sample), sb)
        assertTrue(sb.contains(",1234.56,"))
    }

    @Test fun minimalHandWrittenFile() {
        val result = CsvCodec.read("date,type,amount,category\n2026-12-01,expense,250,Groceries\n2026-12-02,INCOME,\"1,000.50\",\n")
        assertEquals(2, result.records.size)
        assertEquals(25000L, result.records[0].amountPaise)
        assertEquals(100050L, result.records[1].amountPaise)
        assertEquals(Categorizer.OTHER, result.records[1].category)
    }

    @Test fun badRowsAreReported() {
        val result = CsvCodec.read("date,type,amount\n2026-12-01,lunch,250\n")
        assertEquals(0, result.records.size)
        assertEquals(1, result.errors.size)
    }
}
