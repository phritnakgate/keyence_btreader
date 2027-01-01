package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus

enum class MqttStatus { DISABLED, DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, ERROR }

object ConnectionStateRepository {
    private val mqttState = MutableStateFlow(MqttStatus.DISABLED)
    val mqtt = mqttState.asStateFlow()

    fun updateMqtt(status: MqttStatus) {
        mqttState.value = status
    }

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
