package org.bkkz.keyence_btreader.presentation

import android.widget.TextView
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.BleTransport

fun TextView.showBluetoothState(state: TransportState) {
    text =
        when (state) {
            TransportState.Disconnected -> {
                context.getString(R.string.bt_offline)
            }

            TransportState.Connecting -> {
                context.getString(R.string.bt_connecting)
            }

            is TransportState.Connected -> {
                context.getString(R.string.bt_connected, state.deviceName)
            }

            is TransportState.Error -> {
                context.getString(
                    if (state.message == BleTransport.UART_MISMATCH) R.string.bt_mismatch else R.string.bt_failed,
                )
            }
        }
    setTextColor(
        context.getColor(
            when (state) {
                is TransportState.Connected -> R.color.link_ready
                is TransportState.Error -> R.color.link_error
                else -> R.color.link_idle
            },
        ),
    )
}
