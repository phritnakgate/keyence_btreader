package org.bkkz.keyence_btreader.presentation

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.BleTransport
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus
import org.bkkz.keyence_btreader.utils.BluetoothAccess
import org.bkkz.keyence_btreader.utils.BluetoothPermission

// Collect while RESUMED so returning from system settings always checks permission again.
fun Context.bluetoothAccess() =
    callbackFlow {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    trySend(BluetoothPermission.access(context))
                }
            }
        // The Bluetooth stack may run under a separate privileged UID. Read the adapter, never extras.
        ContextCompat.registerReceiver(
            this@bluetoothAccess,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        trySend(BluetoothPermission.access(this@bluetoothAccess))
        awaitClose { unregisterReceiver(receiver) }
    }.distinctUntilChanged()

fun TextView.showBluetoothState(
    state: TransportState,
    access: BluetoothAccess,
) {
    val label =
        when (access) {
            BluetoothAccess.UNSUPPORTED -> R.string.bt_missing
            BluetoothAccess.DENIED -> R.string.bt_needs_access
            BluetoothAccess.DISABLED -> R.string.bt_disabled
            BluetoothAccess.READY -> null
        }
    if (label != null) {
        setText(label)
        setTextColor(context.getColor(R.color.link_idle))
        return
    }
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
                    if (state.message ==
                        BleTransport.UART_MISMATCH
                    ) {
                        R.string.bt_mismatch
                    } else {
                        R.string.bt_failed
                    },
                )
            }
        }
    val color =
        when (state) {
            is TransportState.Connected -> R.color.link_ready
            is TransportState.Error -> R.color.link_error
            else -> R.color.link_idle
        }
    setTextColor(context.getColor(color))
}

fun TextView.showGateway(
    state: TransportState,
    access: BluetoothAccess,
    gateway: GatewayStatus,
) {
    isVisible = access == BluetoothAccess.READY && state is TransportState.Connected
    if (!isVisible) return
    val (label, color) =
        when (gateway) {
            GatewayStatus.UNKNOWN -> R.string.gateway_unknown to R.color.link_idle
            GatewayStatus.ONLINE -> R.string.gateway_online to R.color.link_ready
            GatewayStatus.OFFLINE -> R.string.gateway_offline to R.color.link_error
        }
    setText(label)
    setTextColor(context.getColor(color))
}
