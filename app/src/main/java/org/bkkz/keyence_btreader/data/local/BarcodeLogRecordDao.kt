package org.bkkz.keyence_btreader.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface BarcodeLogRecordDao {
    @Insert
    suspend fun insertLogRecord(record: BarcodeLogRecord): Long

    @Query("SELECT * FROM BarcodeLog WHERE id=:id")
    suspend fun getRecordById(id: Int): BarcodeLogRecord

    @Query("SELECT * FROM BarcodeLog WHERE id=:id AND status < 2")
    suspend fun getPendingRecordById(id: Int): BarcodeLogRecord?

    @Query("SELECT * FROM BarcodeLog ORDER BY scannedTimeStamp DESC")
    fun getAllLogs(): Flow<List<BarcodeLogRecord>>

    @Query("SELECT COUNT(*) FROM BarcodeLog WHERE status < 2")
    fun observePendingCount(): Flow<Int>

    // nextRetryAt also covers the active lease. BLE serializes all writes until ACK/FAIL/timeout.
    @Query(
        """
        SELECT MAX(MIN(nextRetryAt), COALESCE(MAX(CASE
            WHEN :ble AND (deliveryTransport = 'BLE' OR deliveryTransport IS NULL)
            THEN inFlightUntil END), 0))
        FROM BarcodeLog WHERE status < 2
        """,
    )
    fun observeNextAttempt(ble: Boolean): Flow<Long?>

    @Query("SELECT * FROM BarcodeLog WHERE status < 2 AND nextRetryAt <= :now ORDER BY id LIMIT :limit")
    suspend fun getPendingRecords(
        now: Long,
        limit: Int = -1,
    ): List<BarcodeLogRecord>

    @Query(
        """
        UPDATE BarcodeLog SET deliveryTransport = :transport, lastAttemptAt = :now,
            readerIdSnapshot = COALESCE(readerIdSnapshot, :readerId),
            retryCount = retryCount + CASE WHEN lastAttemptAt IS NULL THEN 0 ELSE 1 END,
            deliveryState = 'IN_FLIGHT', inFlightUntil = :until, nextRetryAt = :until
        WHERE id = :id AND status < 2 AND nextRetryAt <= :now
          AND (:transport != 'BLE' OR NOT EXISTS (
              SELECT 1 FROM BarcodeLog WHERE status < 2 AND inFlightUntil > :now
              AND (deliveryTransport = 'BLE' OR deliveryTransport IS NULL)))
        """,
    )
    suspend fun recordAttempt(
        id: Int,
        transport: String,
        readerId: String?,
        now: Long,
        until: Long,
    ): Int

    @Transaction
    suspend fun claimNext(
        transport: String,
        readerId: String?,
        now: Long,
        until: Long,
    ): BarcodeLogRecord? {
        val id = getPendingRecords(now, 1).firstOrNull()?.id ?: return null
        if (recordAttempt(id, transport, readerId, now, until) != 1) return null
        return getPendingRecordById(id)
    }

    // A timeout, a late BLE FAIL and a send completion can race. Only the current attempt may update.
    @Query(
        """
        UPDATE BarcodeLog SET deliveryState = :state,
            status = CASE WHEN :state = 'AWAITING_ACK' THEN 1 ELSE status END,
            nextRetryAt = :retryAt, inFlightUntil = :holdUntil, lastError = :error
        WHERE id = :id AND status < 2 AND lastAttemptAt = :attempt AND deliveryState = :expected
        """,
    )
    suspend fun reschedule(
        id: Int,
        attempt: Long,
        expected: String,
        state: String,
        retryAt: Long,
        holdUntil: Long?,
        error: String?,
    ): Int

    @Query(
        """
        UPDATE BarcodeLog SET status = 2, deliveryState = :state,
            nextRetryAt = 0, inFlightUntil = NULL, lastError = NULL,
            reachedGatewayTimestamp = :timestamp
        WHERE id = :id AND status < 2
        """,
    )
    suspend fun complete(
        id: Int,
        state: String,
        timestamp: Long?,
    ): Int

    @Query("SELECT * FROM BarcodeLog WHERE scannedTimeStamp >= :startDate AND scannedTimeStamp <= :endDate ORDER BY scannedTimeStamp")
    suspend fun getRecordsForCsv(
        startDate: Long,
        endDate: Long,
    ): List<BarcodeLogRecord>

    @Query("DELETE FROM BarcodeLog WHERE status = 2")
    suspend fun clearDeliveredLogs()
}
