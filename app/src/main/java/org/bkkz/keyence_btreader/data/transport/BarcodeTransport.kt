package org.bkkz.keyence_btreader.data.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord

interface BarcodeTransport {
    val type: TransportType
    val readerId: String? get() = null
    val sendTimeoutMs: Long get() = 30_000L
    val state: StateFlow<TransportState>
    val events: Flow<TransportEvent>

    suspend fun connect()

    suspend fun send(record: BarcodeLogRecord): SendResult

    fun disconnect()
}
