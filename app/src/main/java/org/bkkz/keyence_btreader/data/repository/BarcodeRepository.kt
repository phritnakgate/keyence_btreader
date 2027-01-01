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

    suspend fun prepareAttempt(
        id: Int,
        transport: TransportType,
        readerId: String?,
    ): BarcodeLogRecord? {
        val updated = dao.recordAttempt(id, transport.name, readerId, System.currentTimeMillis())
        return if (updated == 1) dao.getPendingRecordById(id) else null
    }

    suspend fun getPendingRecord(id: Int): BarcodeLogRecord? = dao.getPendingRecordById(id)

    suspend fun markAsSent(id: Int) {
        dao.markAsSent(id)
    }

    suspend fun acknowledge(id: Int) {
        dao.markAsAcknowledged(
            id = id,
            timestamp = System.currentTimeMillis(),
        )
    }

    suspend fun getRecordsForCsv(
        start: Long,
        end: Long,
    ): List<BarcodeLogRecord> = dao.getRecordsForCsv(start, end)

    suspend fun clearLogs() {
        dao.clearDeliveredLogs()
    }
}
