package org.bkkz.keyence_btreader.presentation

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.scanner.KeyenceScanner
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.BleTransport
import org.bkkz.keyence_btreader.service.BarcodeQueueProcessor
import org.bkkz.keyence_btreader.service.ScannerController
import org.bkkz.keyence_btreader.utils.BluetoothPermission
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.settingsDataStore
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

class ScannerService : Service() {
    private lateinit var repository: BarcodeRepository
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var transport: BarcodeTransport? = null
    private var session: Job? = null

    private var foregroundReady = false
    private val channelId = "ScannerServiceChannel"
    private val scanner =
        ScannerController(
            createScanner = { KeyenceScanner(this) },
            onBarcode = ::saveScan,
            onError = { error ->
                Log.e("ScannerService", "KEYENCE scanner unavailable", error)
                notifyScannerUnavailable()
            },
        )

    override fun onCreate() {
        super.onCreate()

        if (!BluetoothPermission.canConnect(this)) {
            stopSelf()
            return
        }
        repository = BarcodeRepository(AppDatabase.getDatabase(this).barcodeDao())

        createNotificationChannel()

        val notification: Notification =
            NotificationCompat
                .Builder(this, channelId)
                .setContentTitle(getString(R.string.scanner_notification_title))
                .setContentText(getString(R.string.scanner_notification_text))
                .setSmallIcon(R.mipmap.ic_launcher)
                .build()

        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (error: SecurityException) {
            Log.w("ScannerService", "Bluetooth access changed during startup", error)
            stopSelf()
            return
        } catch (error: ForegroundServiceStartNotAllowedException) {
            Log.w("ScannerService", "Foreground start not allowed", error)
            stopSelf()
            return
        }
        foregroundReady = true
        observeInputMode()
    }

    private fun notifyScannerUnavailable() {
        serviceScope.launch {
            Toast.makeText(this@ScannerService, R.string.scanner_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun observeInputMode() {
        val settings = SettingsRepository(applicationContext.settingsDataStore)
        // The SDK waits up to 20 seconds for its system service. Serialize start/stop
        // off the UI thread and interrupt a pending start on mode change or shutdown.
        serviceScope.launch(Dispatchers.IO) {
            try {
                settings.settings
                    .retryWhen { cause, _ ->
                        if (cause !is IOException) return@retryWhen false
                        Log.w("ScannerService", "Cannot read input mode", cause)
                        delay(2000.milliseconds)
                        true
                    }.map { it.inputMode }
                    .distinctUntilChanged()
                    .collectLatest { mode ->
                        if (mode == InputMode.KEYENCE && Build.HARDWARE in setOf("ranchu", "goldfish")) {
                            notifyScannerUnavailable()
                        } else {
                            runInterruptible { scanner.setMode(mode) }
                        }
                    }
            } finally {
                scanner.stop()
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (!foregroundReady || !BluetoothPermission.canConnect(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_CONNECT -> intent.getStringExtra(EXTRA_MAC)?.let(::connectToDevice)
            ACTION_DISCONNECT -> disconnectDevice()
        }
        return START_STICKY
    }

    private fun disconnectDevice() {
        session?.cancel()
        session = null
        transport?.disconnect()
        transport = null
        ConnectionStateRepository.updateBluetooth(TransportState.Disconnected)
    }

    private fun connectToDevice(macAddress: String) {
        disconnectDevice()
        val next: BarcodeTransport = BleTransport(this, macAddress, ConnectionStateRepository::updateGateway)
        transport = next
        session =
            serviceScope.launch {
                next.connect()
                launch {
                    next.state.collect(ConnectionStateRepository::updateBluetooth)
                }
                BarcodeQueueProcessor(
                    repository = repository,
                    transport = next,
                    onSendFailed = { reason ->
                        Log.w("ScannerService", reason)
                        Toast.makeText(this@ScannerService, R.string.bt_send_failed, Toast.LENGTH_SHORT).show()
                    },
                    onDeliveryFailed = { reason -> Log.w("ScannerService", reason) },
                    onError = { error -> Log.e("ScannerService", "Queue operation failed", error) },
                ).run()
            }
    }

    companion object {
        const val ACTION_CONNECT = "ACTION_CONNECT_ESP"
        const val ACTION_DISCONNECT = "ACTION_DISCONNECT_ESP"
        const val EXTRA_MAC = "EXTRA_MAC_ADDRESS"

        fun start(
            context: Context,
            action: String? = null,
            mac: String? = null,
        ) {
            val intent = Intent(context, ScannerService::class.java).setAction(action)
            if (mac != null) intent.putExtra(EXTRA_MAC, mac)
            if (!BluetoothPermission.canConnect(context)) {
                Toast.makeText(context, R.string.bt_permission_denied, Toast.LENGTH_LONG).show()
                return
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: SecurityException) {
                Toast.makeText(context, R.string.bt_permission_denied, Toast.LENGTH_LONG).show()
            } catch (_: ForegroundServiceStartNotAllowedException) {
                Toast.makeText(context, R.string.service_start_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun saveScan(barcode: String) {
        serviceScope.launch {
            try {
                repository.saveBarcode(barcode)
            } catch (error: SQLiteException) {
                Log.e("ScannerService", "Cannot save barcode", error)
                Toast.makeText(this@ScannerService, R.string.scan_save_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            val intent = Intent("ACTION_BARCODE_SCANNED")
            intent.putExtra("EXTRA_BARCODE_DATA", barcode)
            intent.setPackage(packageName)
            sendBroadcast(intent)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        disconnectDevice()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val serviceChannel =
            NotificationChannel(
                channelId,
                getString(R.string.scanner_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(serviceChannel)
    }
}
