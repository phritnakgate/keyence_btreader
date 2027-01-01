package org.bkkz.keyence_btreader.presentation.state

import androidx.annotation.StringRes
import org.bkkz.keyence_btreader.data.repository.MqttStatus
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus
import org.bkkz.keyence_btreader.utils.InputMode

data class MainUiState(
    val inputMode: InputMode? = null,
    val gateway: GatewayStatus = GatewayStatus.UNKNOWN,
    val pendingCountFailed: Boolean = false,
    val pendingCount: Int? = null,
    val mqtt: MqttStatus = MqttStatus.DISABLED,
    val manualDraft: String = "",
    val lastScan: String = "",
    val transportState: TransportState = TransportState.Disconnected,
    val isSaving: Boolean = false,
    val switchingMode: Boolean = false,
    @param:StringRes val error: Int? = null,
    val queued: Boolean = false,
) {
    val manual: Boolean get() = inputMode == InputMode.MANUAL
    val barcode: String get() = if (manual) manualDraft else lastScan
    val busy: Boolean get() = isSaving || switchingMode
}
