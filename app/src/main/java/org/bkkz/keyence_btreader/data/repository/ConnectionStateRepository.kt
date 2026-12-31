package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bkkz.keyence_btreader.data.transport.TransportState

/** The service owns the live connection. Never persist a connected state across process death. */
object ConnectionStateRepository {
    private val bluetoothState = MutableStateFlow<TransportState>(TransportState.Disconnected)
    val bluetooth = bluetoothState.asStateFlow()

    fun updateBluetooth(state: TransportState) {
        bluetoothState.value = state
    }
}
