package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus

/** The service owns the live connection. Never persist a connected state across process death. */
object ConnectionStateRepository {
    private val bluetoothState = MutableStateFlow<TransportState>(TransportState.Disconnected)
    val bluetooth = bluetoothState.asStateFlow()

    private val gatewayState = MutableStateFlow(GatewayStatus.UNKNOWN)
    val gateway = gatewayState.asStateFlow()

    fun updateGateway(status: GatewayStatus) {
        gatewayState.value = status
    }

    fun updateBluetooth(state: TransportState) {
        bluetoothState.value = state
    }
}
