package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecordDao

internal class MemoryDao : BarcodeLogRecordDao {
    private var sequence = 0
    private val rows = mutableMapOf<Int, BarcodeLogRecord>()
    private val changes = MutableStateFlow(0)
    var failNextRead = false

    private fun put(row: BarcodeLogRecord): Int {
        rows[row.id] = row
        changes.value++
        return 1
    }

    fun add(id: Int) {
        sequence = maxOf(sequence, id)
        put(BarcodeLogRecord(id, "00$id", 0, 0L))
    }

    fun status(id: Int) = rows.getValue(id).status.toInt()

    private fun bleUntil() =
        rows.values
            .filter { it.status < 2 && it.deliveryTransport != "MQTT" }
            .mapNotNull { it.inFlightUntil }
            .maxOrNull() ?: 0L

    override fun observeNextAttempt(ble: Boolean) =
        changes.map {
            rows.values
                .filter { it.status < 2 }
                .minOfOrNull { it.nextRetryAt }
                ?.coerceAtLeast(if (ble) bleUntil() else 0L)
        }

    override suspend fun getPendingRecords(
        now: Long,
        limit: Int,
    ): List<BarcodeLogRecord> {
        if (failNextRead) {
            failNextRead = false
            error("read failed")
        }
        return rows.values
            .asSequence()
            .filter { it.status < 2 && it.nextRetryAt <= now }
            .take(
                if (limit <
                    0
                ) {
                    Int.MAX_VALUE
                } else {
                    limit
                },
            ).toList()
    }

    override suspend fun getPendingRecordById(id: Int) = rows[id]?.takeIf { it.status < 2 }

    override suspend fun complete(
        id: Int,
        state: String,
        timestamp: Long?,
    ): Int {
        val row = getPendingRecordById(id) ?: return 0
        return put(
            row.copy(
                status = 2,
                deliveryState = state,
                reachedGatewayTimestamp = timestamp,
                nextRetryAt = 0,
                inFlightUntil = null,
                lastError = null,
            ),
        )
    }

    override suspend fun insertLogRecord(record: BarcodeLogRecord): Long {
        val id = ++sequence
        put(record.copy(id = id))
        return id.toLong()
    }

    override suspend fun recordAttempt(
        id: Int,
        transport: String,
        readerId: String?,
        now: Long,
        until: Long,
    ): Int {
        val row = getPendingRecordById(id)?.takeIf { it.nextRetryAt <= now } ?: return 0
        if (transport == "BLE" && bleUntil() > now) return 0
        return put(
            row.copy(
                deliveryTransport = transport,
                lastAttemptAt = now,
                readerIdSnapshot = row.readerIdSnapshot ?: readerId,
                deliveryState = "IN_FLIGHT",
                nextRetryAt = until,
                inFlightUntil = until,
                retryCount = row.retryCount + if (row.lastAttemptAt == null) 0 else 1,
            ),
        )
    }

    override suspend fun reschedule(
        id: Int,
        attempt: Long,
        expected: String,
        state: String,
        retryAt: Long,
        holdUntil: Long?,
        error: String?,
    ): Int {
        val row = getPendingRecordById(id) ?: return 0
        if (row.lastAttemptAt != attempt || row.deliveryState != expected) return 0
        return put(
            row.copy(
                deliveryState = state,
                status = if (state == "AWAITING_ACK") 1 else row.status,
                nextRetryAt = retryAt,
                inFlightUntil = holdUntil,
                lastError = error,
            ),
        )
    }

    override suspend fun getRecordById(id: Int) = rows.getValue(id)

    override fun observePendingCount() = changes.map { rows.values.count { it.status < 2 } }

    override fun getAllLogs() = changes.map { rows.values.toList() }

    override suspend fun getRecordsForCsv(
        startDate: Long,
        endDate: Long,
    ) = error("unused")

    override suspend fun clearDeliveredLogs() {
        rows.entries.removeAll { it.value.status.toInt() == 2 }
        changes.value++
    }
}
