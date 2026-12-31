package org.bkkz.keyence_btreader.data.repository

import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecordDao

internal class MemoryDao : BarcodeLogRecordDao {
    private val rows = mutableMapOf<Int, BarcodeLogRecord>()
    var failNextRead = false

    fun add(id: Int) {
        rows[id] = BarcodeLogRecord(id, "00$id", 0, 0L)
    }

    fun status(id: Int) = rows.getValue(id).status.toInt()

    override suspend fun getPendingRecords(): List<BarcodeLogRecord> {
        if (failNextRead) {
            failNextRead = false
            error("read failed")
        }
        return rows.values.filter { it.status < 2 }.map { it.copy() }
    }

    override suspend fun getPendingRecordById(id: Int) = rows[id]?.takeIf { it.status < 2 }

    override suspend fun markAsSent(id: Int): Int {
        if (status(id) != 0) return 0
        rows.getValue(id).status = 1
        return 1
    }

    override suspend fun markAsAcknowledged(
        id: Int,
        timestamp: Long,
    ): Int {
        val row = getPendingRecordById(id) ?: return 0
        row.status = 2
        row.reachedGatewayTimestamp = timestamp
        return 1
    }

    override suspend fun insertLogRecord(record: BarcodeLogRecord): Long {
        val id = (rows.keys.maxOrNull() ?: 0) + 1
        rows[id] = record.copy(id = id)
        return id.toLong()
    }

    override suspend fun updateLogRecord(record: BarcodeLogRecord) = error("unused")

    override suspend fun getRecordById(id: Int) = error("unused")

    override fun observePendingCount() = error("unused")

    override fun getAllLogs() = error("unused")

    override suspend fun getRecordsForCsv(
        startDate: Long,
        endDate: Long,
    ) = error("unused")

    override suspend fun clearAllLogs() = error("unused")
}
