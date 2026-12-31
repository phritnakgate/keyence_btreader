package org.bkkz.keyence_btreader.presentation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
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
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.BleTransport
import org.bkkz.keyence_btreader.service.BarcodeQueueProcessor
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
                BarcodeQueueProcessor(
                    repository = repository,
                    transport = if (IS_APP_ON_EMULATOR) emulatorLink(next) else next,
                    onSendFailed = { reason ->
                        Log.w("ScannerService", reason)
                        broadcastBtStatus(BluetoothStatus.FAILED_TO_SEND_DATA)
                    },
                    onDeliveryFailed = { reason -> Log.w("ScannerService", reason) },
                    onError = { error -> Log.e("ScannerService", "Queue operation failed", error) },
                ).run()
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

    // Keep the legacy emulator delay out of the production queue until Manual Mode replaces it.
    private fun emulatorLink(link: BarcodeTransport): BarcodeTransport =
        object : BarcodeTransport by link {
            override suspend fun send(
                recordId: Int,
                barcode: String,
            ): SendResult {
                repository.markAsSent(recordId)
                delay(2500.milliseconds)
                return SendResult.Confirmed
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
