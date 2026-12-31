package org.bkkz.keyence_btreader.presentation.log_screen

import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId

class LogReportTest {
    private fun instant(value: String) = Instant.parse(value).toEpochMilli()

    private fun row(
        time: Long,
        value: String,
    ) = BarcodeLogRecord(1, value, 0, time)

    private val start = instant("2026-12-30T00:00:00Z")
    private val end = instant("2026-12-31T00:00:00Z")
    private val zone = ZoneId.of("Asia/Bangkok")

    @Test
    fun includesBothFullLocalDays() {
        val range = localDayRange(start, end, zone)
        assertEquals(instant("2026-12-29T17:00:00Z"), range.first)
        assertEquals(instant("2026-12-31T16:59:59.999Z"), range.last)
    }

    @Test
    fun dateAndSearchComposeAndClear() {
        val range = localDayRange(start, start, zone)
        val rows =
            listOf(
                row(range.first - 1, "ABC"),
                row(range.first, "00abc"),
                row(range.last, "AbC"),
                row(range.last, "XYZ"),
                row(range.last + 1, "ABC"),
            )
        assertEquals(rows.slice(1..2), filterLogs(rows, "ABC", range))
        assertEquals(rows, filterLogs(rows, "", null))
    }

    @Test
    fun csvPreservesHeadersAndQuotesSpecialCharacters() {
        val writer = StringWriter()
        writeCsv(writer, listOf(row(start, "00,\"A\"")), start..end)
        assertTrue(writer.toString().startsWith("\uFEFFKeyence Scanned Log\n"))
        assertTrue(writer.toString().contains("Barcode,Status,Scanned Time,Gateway Time\n\"00,\"\"A\"\"\",0,"))
        assertTrue(writer.toString().endsWith(",N/A\n"))
    }
}
