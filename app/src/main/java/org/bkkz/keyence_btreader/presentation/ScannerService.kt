package org.bkkz.keyence_btreader.presentation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.keyence.autoid.sdk.scan.DecodeResult
import com.keyence.autoid.sdk.scan.ScanManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.BleTransport
import org.bkkz.keyence_btreader.utils.BluetoothStatus
import kotlin.time.Duration.Companion.milliseconds

class ScannerService :
    Service(),
    ScanManager.DataListener {
    private lateinit var repository: BarcodeRepository
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var transport: BarcodeTransport? = null
    private var session: Job? = null

    // Keyence ScanManager
    private lateinit var scanManager: ScanManager
    private val channelId = "ScannerServiceChannel"

    // For testing purpose
    companion object {
        const val IS_APP_ON_EMULATOR = true
    }

    override fun onCreate() {
        super.onCreate()

        repository = BarcodeRepository(AppDatabase.getDatabase(this).barcodeDao())

        createNotificationChannel()

        val notification: Notification =
            NotificationCompat
                .Builder(this, channelId)
                .setContentTitle("Scanner App Working")
                .setContentText("Listening for Barcodes (BLE Mode)")
                .setSmallIcon(R.mipmap.ic_launcher)
                .build()

        startForeground(
            1,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (!IS_APP_ON_EMULATOR) {
            setupScanner()
        }

        startQueueWorker()
    }

    private fun setupScanner() {
        scanManager = ScanManager.createScanManager(this)
        scanManager.addDataListener(this)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == "ACTION_CONNECT_ESP") {
            val macAddress = intent.getStringExtra("EXTRA_MAC_ADDRESS")
            if (macAddress != null) {
                connectToDevice(macAddress)
            }
        }
        return START_STICKY
    }

    private fun connectToDevice(macAddress: String) {
        session?.cancel()
        transport?.disconnect()
        val next: BarcodeTransport = BleTransport(this, macAddress)
        transport = next
        session =
            serviceScope.launch {
                next.connect()
                launch {
                    next.state.collect { state ->
                        when (state) {
                            TransportState.Connecting -> {
                                Log.d("ScannerService", "Connecting to ESP")
                            }

                            TransportState.Disconnected -> {
                                broadcastBtStatus(BluetoothStatus.DISCONNECT)
                            }

                            is TransportState.Connected -> {
                                broadcastBtStatus(BluetoothStatus.CONNECTION_SUCCESS, state.deviceName)
                            }

                            is TransportState.Error -> {
                                val status =
                                    if (state.message == BleTransport.UART_MISMATCH) {
                                        BluetoothStatus.SERVICE_MISMATCH
                                    } else {
                                        BluetoothStatus.CONNECTION_FAILED
                                    }
                                broadcastBtStatus(status)
                            }
                        }
                    }
                }
                next.events.collect { event ->
                    when (event) {
                        is TransportEvent.Acknowledged -> {
                            try {
                                repository.acknowledge(event.recordId)
                            } catch (error: SQLiteException) {
                                Log.e("ScannerService", "Cannot save ACK", error)
                            }
                        }

                        is TransportEvent.Failed -> {
                            Log.w("ScannerService", event.reason)
                        }
                    }
                }
            }
    }

    private fun broadcastBtStatus(
        status: BluetoothStatus,
        deviceName: String? = null,
    ) {
        val intent = Intent("ACTION_BT_STATUS")
        intent.putExtra("EXTRA_STATUS", status)
        intent.putExtra("EXTRA_DEVICE_NAME", deviceName)
        intent.setPackage(packageName)
        sendBroadcast(intent)
    }

    override fun onDataReceived(p0: DecodeResult?) {
        val data = p0?.data ?: ""
        Log.i("ScannerService", "Read: $data")
        if (data.isNotEmpty()) {
            val intent = Intent("ACTION_BARCODE_SCANNED")
            intent.putExtra("EXTRA_BARCODE_DATA", data)
            intent.setPackage(packageName)
            sendBroadcast(intent)

            serviceScope.launch {
                if (data.isNotBlank()) repository.saveBarcode(data)
            }
        }
    }

    private suspend fun sendDataToESP32(
        link: BarcodeTransport,
        record: BarcodeLogRecord,
    ) {
        if (IS_APP_ON_EMULATOR) {
            repository.markAsSent(record.id)
            delay(2500.milliseconds)
            repository.acknowledge(record.id)
            return
        }

        when (link.send(record.id, record.barcode)) {
            SendResult.AwaitingAck -> repository.markAsSent(record.id)
            SendResult.Confirmed -> repository.acknowledge(record.id)
            is SendResult.Failed -> broadcastBtStatus(BluetoothStatus.FAILED_TO_SEND_DATA)
            SendResult.Unavailable, SendResult.Unknown -> Unit
        }
    }

    private fun startQueueWorker() {
        serviceScope.launch {
            while (isActive) {
                val link = transport
                if (link != null && link.state.value is TransportState.Connected) {
                    try {
                        for (item in repository.getPendingRecords()) {
                            val record = repository.getPendingRecord(item.id) ?: continue
                            if (transport !== link || link.state.value !is TransportState.Connected) break
                            sendDataToESP32(link, record)
                            delay(3000.milliseconds)
                        }
                    } catch (error: SQLiteException) {
                        Log.e("ScannerService", "Queue database operation failed", error)
                    }
                }
                delay(1000.milliseconds)
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        transport?.disconnect()
        if (::scanManager.isInitialized) {
            scanManager.removeDataListener(this)
            scanManager.releaseScanManager()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val serviceChannel =
            NotificationChannel(
                channelId,
                "Scanner Service Background",
                NotificationManager.IMPORTANCE_LOW,
            )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(serviceChannel)
    }
}
