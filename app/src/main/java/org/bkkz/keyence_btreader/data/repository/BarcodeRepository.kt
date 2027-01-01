package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.flow.Flow
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecordDao
import org.bkkz.keyence_btreader.data.transport.TransportType

class BarcodeRepository(
    private val dao: BarcodeLogRecordDao,
) {
    fun observeLogs(): Flow<List<BarcodeLogRecord>> = dao.getAllLogs()

    suspend fun saveBarcode(
        barcode: String,
        readerId: String? = null,
    ): Long {
        require(barcode.isNotBlank())

        return dao.insertLogRecord(
            BarcodeLogRecord(
                barcode = barcode,
                readerIdSnapshot = readerId?.trim()?.ifEmpty { null },
                status = 0,
                scannedTimeStamp = System.currentTimeMillis(),
            ),
        )
    }

    fun observePendingCount(): Flow<Int> = dao.observePendingCount()

    suspend fun getPendingRecords(): List<BarcodeLogRecord> = dao.getPendingRecords(System.currentTimeMillis())

    fun observeNextAttempt(ble: Boolean) = dao.observeNextAttempt(ble)

    suspend fun claimNext(
        transport: TransportType,
        readerId: String?,
        now: Long,
        leaseMs: Long,
    ): BarcodeLogRecord? = dao.claimNext(transport.name, readerId, now, now + leaseMs)

    suspend fun reschedule(
        row: BarcodeLogRecord,
        state: String,
        retryAt: Long,
        holdUntil: Long?,
        error: String?,
    ) {
        dao.reschedule(row.id, requireNotNull(row.lastAttemptAt), row.deliveryState, state, retryAt, holdUntil, error)
    }

    suspend fun getPendingRecord(id: Int): BarcodeLogRecord? = dao.getPendingRecordById(id)

    suspend fun acknowledge(id: Int) {
        dao.complete(id, "DELIVERED", System.currentTimeMillis())
    }

    suspend fun sentUnconfirmed(id: Int) {
        dao.complete(id, "SENT_UNCONFIRMED", null)
    }

    suspend fun getRecordsForCsv(
        start: Long,
        end: Long,
    ): List<BarcodeLogRecord> = dao.getRecordsForCsv(start, end)

    suspend fun clearLogs() {
        dao.clearDeliveredLogs()
    }
}
