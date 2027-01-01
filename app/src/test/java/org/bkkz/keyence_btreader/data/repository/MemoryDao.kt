package org.bkkz.keyence_btreader.data.repository

import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecordDao

internal class MemoryDao : BarcodeLogRecordDao {
    private var sequence = 0
    private val rows = mutableMapOf<Int, BarcodeLogRecord>()
    var failNextRead = false

    fun add(id: Int) {
        sequence = maxOf(sequence, id)
        rows[id] = BarcodeLogRecord(id, "00$id", 0, 0L)
    }

    fun status(id: Int) = rows.getValue(id).status.toInt()

    override suspend fun getPendingRecords(now: Long): List<BarcodeLogRecord> {
        if (failNextRead) {
            failNextRead = false
            error("read failed")
        }
        return rows.values.filter { it.status < 2 && it.nextRetryAt <= now }.map { it.copy() }
    }

    override suspend fun getPendingRecordById(id: Int) = rows[id]?.takeIf { it.status < 2 }

    override suspend fun markAsSent(id: Int): Int {
        if (status(id) != 0) return 0
        rows[id] = rows.getValue(id).copy(status = 1, deliveryState = "AWAITING_ACK")
        return 1
    }

    override suspend fun markAsAcknowledged(
        id: Int,
        timestamp: Long,
    ): Int {
        val row = getPendingRecordById(id) ?: return 0
        rows[id] = row.copy(status = 2, deliveryState = "DELIVERED", reachedGatewayTimestamp = timestamp, nextRetryAt = 0)
        return 1
    }

    override suspend fun insertLogRecord(record: BarcodeLogRecord): Long {
        val id = ++sequence
        rows[id] = record.copy(id = id)
        return id.toLong()
    }

    override suspend fun recordAttempt(
        id: Int,
        transport: String,
        readerId: String?,
        now: Long,
    ): Int {
        val row = getPendingRecordById(id)?.takeIf { it.nextRetryAt <= now } ?: return 0
        rows[id] = row.copy(deliveryTransport = transport, lastAttemptAt = now, readerIdSnapshot = row.readerIdSnapshot ?: readerId)
        return 1
    }

    override suspend fun getRecordById(id: Int) = error("unused")

    override fun observePendingCount() = error("unused")

    override fun getAllLogs() = error("unused")

    override suspend fun getRecordsForCsv(
        startDate: Long,
        endDate: Long,
    ) = error("unused")

    override suspend fun clearDeliveredLogs() {
        rows.entries.removeAll { it.value.status.toInt() == 2 }
    }
}
