package org.bkkz.keyence_btreader.data.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface BarcodeTransport {
    val type: TransportType
    val state: StateFlow<TransportState>
    val events: Flow<TransportEvent>

    suspend fun connect()

    suspend fun send(
        recordId: Int,
        barcode: String,
    ): SendResult

    fun disconnect()
}
