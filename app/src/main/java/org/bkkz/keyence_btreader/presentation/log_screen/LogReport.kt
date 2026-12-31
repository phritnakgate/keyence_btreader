package org.bkkz.keyence_btreader.presentation.log_screen

import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.utils.BarcodeLogType
import java.io.Writer
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

// MaterialDatePicker represents calendar days as UTC midnights, not local timestamps.
internal fun localDayRange(
    start: Long,
    end: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): LongRange {
    fun day(value: Long) = Instant.ofEpochMilli(value).atZone(ZoneOffset.UTC).toLocalDate()
    val first = day(start).atStartOfDay(zone).toInstant().toEpochMilli()
    val after =
        day(end)
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()
    return first until after
}

internal fun filterLogs(
    records: List<BarcodeLogRecord>,
    query: String,
    range: LongRange?,
): List<BarcodeLogRecord> {
    if (query.isBlank() && range == null) return records
    return records.filter {
        (query.isBlank() || it.barcode.contains(query, ignoreCase = true)) &&
            (range == null || it.scannedTimeStamp in range)
    }
}

private fun csvField(value: String): String = if (value.any { it in ",\"\r\n" }) "\"${value.replace("\"", "\"\"")}\"" else value

internal fun writeCsv(
    writer: Writer,
    records: List<BarcodeLogRecord>,
    range: LongRange,
) {
    val zone = ZoneId.systemDefault()
    val timestamp = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.ROOT).withZone(zone)
    val date = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT).withZone(zone)

    fun format(value: Long) = timestamp.format(Instant.ofEpochMilli(value))
    writer.append("\uFEFFKeyence Scanned Log\n")
    writer.append("From: ${date.format(Instant.ofEpochMilli(range.first))} - ${date.format(Instant.ofEpochMilli(range.last))}\n")
    writer.append("Status Description: \nStatus Code,Description\n")
    for (type in BarcodeLogType.entries) {
        writer.append("${type.logCode},${csvField(type.logDesc)}\n")
    }
    writer.append("\nBarcode,Status,Scanned Time,Gateway Time\n")
    for ((_, barcode, status, scannedTimeStamp, reachedGatewayTimestamp) in records) {
        val gateway = reachedGatewayTimestamp?.takeIf { it > 0 }?.let(::format) ?: "N/A"
        writer.append("${csvField(barcode)},$status,${format(scannedTimeStamp)},$gateway\n")
    }
}
