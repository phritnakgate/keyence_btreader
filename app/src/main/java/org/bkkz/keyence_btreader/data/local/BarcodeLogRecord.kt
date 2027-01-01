package org.bkkz.keyence_btreader.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "BarcodeLog")
data class BarcodeLogRecord(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val barcode: String,
    var status: Short,
    val scannedTimeStamp: Long,
    var reachedGatewayTimestamp: Long? = null,
    val deliveryTransport: String? = null,
    @ColumnInfo(defaultValue = "'READY'") val deliveryState: String = "READY",
    @ColumnInfo(defaultValue = "0") val retryCount: Int = 0,
    val lastAttemptAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val nextRetryAt: Long = 0,
    val lastError: String? = null,
    val readerIdSnapshot: String? = null,
    val inFlightUntil: Long? = null,
)
