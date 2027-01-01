package org.bkkz.keyence_btreader.data.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.utils.BluetoothPermission

// All session mutations, GATT callbacks and timeouts run on the same looper.
@SuppressLint("MissingPermission")
class BleTransport(
    context: Context,
    private val macAddress: String,
    private val onGateway: (GatewayStatus) -> Unit = {},
) : BarcodeTransport {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val connection = MutableStateFlow<TransportState>(TransportState.Disconnected)
    private val responses = Channel<TransportEvent>(Channel.UNLIMITED)
    override val type = TransportType.BLE
    override val state = connection.asStateFlow()
    override val events = responses.receiveAsFlow()

    private enum class Operation {
        CONNECT,
        DISCOVER,
        SUBSCRIBE,
        MTU,
        WRITE,
    }

    private var active: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var operation: Operation? = null
    private var writingId: Int? = null
    private var mtu = DEFAULT_MTU

    private val timeout =
        Runnable {
            val gatt = active ?: return@Runnable
            // The subscription is already active. MTU negotiation is optional.
            if (operation == Operation.MTU) {
                ready(gatt)
            } else {
                fail("Timed out during $operation")
            }
        }

    private fun waitFor(next: Operation) {
        handler.removeCallbacks(timeout)
        operation = next
        handler.postDelayed(timeout, if (next == Operation.MTU) 5000L else 15000L)
    }

    override suspend fun connect() =
        withContext(Dispatchers.Main.immediate) {
            close(TransportState.Connecting)
            if (!BluetoothPermission.canConnect(app)) {
                return@withContext fail("Bluetooth permission denied")
            }
            try {
                val device = app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(macAddress)
                active = device?.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_AUTO, BluetoothDevice.PHY_LE_1M_MASK, handler)
                if (active == null) fail("Cannot open GATT") else waitFor(Operation.CONNECT)
            } catch (error: RuntimeException) {
                fail(error.message ?: "Connection failed")
            }
        }

    private fun onActive(
        gatt: BluetoothGatt,
        expected: Operation? = null,
        action: () -> Unit,
    ) {
        if (active !== gatt || (expected != null && operation != expected)) return
        if (!BluetoothPermission.canConnect(app)) return fail("Bluetooth permission denied")
        try {
            action()
        } catch (error: RuntimeException) {
            fail(error.message ?: "GATT operation failed")
        }
    }

    private val callback =
        object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                gatt: BluetoothGatt,
                status: Int,
                newState: Int,
            ) = onActive(gatt) {
                when {
                    status != BluetoothGatt.GATT_SUCCESS -> {
                        fail("GATT connection error $status")
                    }

                    newState == BluetoothProfile.STATE_DISCONNECTED -> {
                        close(TransportState.Disconnected)
                    }

                    newState == BluetoothProfile.STATE_CONNECTED && operation == Operation.CONNECT -> {
                        if (gatt.discoverServices()) waitFor(Operation.DISCOVER) else fail("Discovery rejected")
                    }
                }
            }

            override fun onServicesDiscovered(
                gatt: BluetoothGatt,
                status: Int,
            ) = onActive(gatt, Operation.DISCOVER) {
                if (status != BluetoothGatt.GATT_SUCCESS) return@onActive fail("Discovery failed: $status")
                val uart = gatt.getService(BleProtocol.SERVICE_UUID) ?: return@onActive fail(UART_MISMATCH)
                rx = uart.getCharacteristic(BleProtocol.RX_UUID) ?: return@onActive fail(UART_MISMATCH)
                val tx = uart.getCharacteristic(BleProtocol.TX_UUID) ?: return@onActive fail(UART_MISMATCH)
                val descriptor = tx.getDescriptor(BleProtocol.CCCD_UUID) ?: return@onActive fail(UART_MISMATCH)
                if (!gatt.setCharacteristicNotification(tx, true) ||
                    gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) != BluetoothStatusCodes.SUCCESS
                ) {
                    return@onActive fail("Cannot enable UART notifications")
                }
                waitFor(Operation.SUBSCRIBE)
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) = onActive(gatt, Operation.SUBSCRIBE) {
                if (descriptor.uuid != BleProtocol.CCCD_UUID || descriptor.characteristic.uuid != BleProtocol.TX_UUID) return@onActive
                if (status != BluetoothGatt.GATT_SUCCESS) return@onActive fail("Notification setup failed: $status")
                if (gatt.requestMtu(BleProtocol.REQUESTED_MTU)) waitFor(Operation.MTU) else ready(gatt)
            }

            override fun onMtuChanged(
                gatt: BluetoothGatt,
                mtu: Int,
                status: Int,
            ) = onActive(gatt) {
                if (status == BluetoothGatt.GATT_SUCCESS && mtu >= DEFAULT_MTU) this@BleTransport.mtu = mtu
                if (operation == Operation.MTU) ready(gatt)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                if (active !== gatt || characteristic.uuid != BleProtocol.TX_UUID) return
                val event = BleProtocol.decode(value)
                if (event != null) {
                    responses.trySend(event)
                } else {
                    BleProtocol.decodeGateway(value)?.let(onGateway)
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) = onActive(gatt, Operation.WRITE) {
                if (characteristic.uuid != BleProtocol.RX_UUID) return@onActive
                handler.removeCallbacks(timeout)
                operation = null
                // A successful GATT write is not the gateway ACK.
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    responses.trySend(TransportEvent.Failed(writingId, "GATT write failed: $status"))
                }
                writingId = null
            }
        }

    private fun ready(gatt: BluetoothGatt) {
        handler.removeCallbacks(timeout)
        operation = null
        val name =
            try {
                gatt.device.name
            } catch (_: SecurityException) {
                return fail("Bluetooth permission denied")
            }
        connection.value = TransportState.Connected(name ?: macAddress)
    }

    override suspend fun send(record: BarcodeLogRecord): SendResult =
        withContext(Dispatchers.Main.immediate) {
            val gatt = active ?: return@withContext SendResult.Unavailable
            val target = rx ?: return@withContext SendResult.Unavailable
            if (connection.value !is TransportState.Connected || operation != null) return@withContext SendResult.Unavailable
            if (!BluetoothPermission.canConnect(app)) {
                fail("Bluetooth permission denied")
                return@withContext SendResult.Unavailable
            }
            val recordId = record.id
            val payload = BleProtocol.encode(recordId, record.barcode)
            // Preserve the original single write and let Android handle long writes.
            if (payload.size > 512) return@withContext SendResult.Failed("Frame exceeds GATT attribute limit")
            if (payload.size > mtu - 3) Log.d("BleTransport", "Long write requested for MTU $mtu")
            try {
                val result = gatt.writeCharacteristic(target, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                if (result != BluetoothStatusCodes.SUCCESS) return@withContext SendResult.Failed("Write rejected: $result")
                writingId = recordId
                waitFor(Operation.WRITE)
                SendResult.AwaitingAck
            } catch (error: RuntimeException) {
                fail(error.message ?: "GATT write interrupted")
                SendResult.Unknown
            }
        }

    override fun disconnect() {
        if (Looper.myLooper() == handler.looper) {
            close(TransportState.Disconnected)
        } else {
            handler.post { close(TransportState.Disconnected) }
        }
    }

    private fun fail(reason: String) {
        Log.w("BleTransport", reason)
        close(TransportState.Error(reason))
    }

    private fun close(state: TransportState) {
        handler.removeCallbacks(timeout)
        val previous = active
        active = null
        rx = null
        writingId = null
        operation = null
        mtu = DEFAULT_MTU
        onGateway(GatewayStatus.UNKNOWN)
        connection.value = state
        if (previous != null) {
            runCatching { previous.disconnect() }.onFailure { Log.w("BleTransport", "Disconnect failed", it) }
            runCatching { previous.close() }.onFailure { Log.w("BleTransport", "Close failed", it) }
        }
    }

    companion object {
        const val UART_MISMATCH = "UART Service Mismatch"
        private const val DEFAULT_MTU = 23
    }
}
