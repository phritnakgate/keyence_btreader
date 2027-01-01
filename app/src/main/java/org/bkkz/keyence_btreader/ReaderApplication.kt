package org.bkkz.keyence_btreader

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.network.NetworkMonitor
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.service.BarcodeQueueProcessor
import org.bkkz.keyence_btreader.service.DeliveryCoordinator
import org.bkkz.keyence_btreader.service.DeliveryRecoveryWorker
import org.bkkz.keyence_btreader.service.MqttConnectionManager
import org.bkkz.keyence_btreader.utils.settingsDataStore

class ReaderApplication : Application() {
    private val bluetooth = MutableStateFlow<BarcodeTransport?>(null)
    private val repository by lazy { BarcodeRepository(AppDatabase.getDatabase(this).barcodeDao()) }
    private val settings by lazy { SettingsRepository(settingsDataStore) }
    internal val delivery by lazy {
        DeliveryCoordinator(
            repository.observePendingCount(),
            settings.settings.map { it.mqtt.enabled }.retryWhen { error, _ ->
                Log.w("Delivery", "Cannot read MQTT settings", error)
                delay(5_000L)
                true
            },
        )
    }
    private val queue by lazy {
        BarcodeQueueProcessor(
            repository = repository,
            onSendFailed = { type, reason ->
                Log.w("Delivery", reason)
                if (type == TransportType.BLE) Toast.makeText(this, R.string.bt_send_failed, Toast.LENGTH_SHORT).show()
            },
            onDeliveryFailed = { reason -> Log.w("Delivery", reason) },
            onError = { error -> Log.e("Delivery", "Queue operation failed", error) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        val process = ProcessLifecycleOwner.get()
        val manager =
            MqttConnectionManager(
                settings.mqttConnections,
                NetworkMonitor(this).state,
                ConnectionStateRepository::updateMqtt,
            )
        process.lifecycleScope.launch {
            DeliveryRecoveryWorker.schedule(this@ReaderApplication, delivery.needsRecovery)
        }
        process.lifecycleScope.launch {
            delivery.run(
                visible = process.lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
                scannerConnected = ConnectionStateRepository.bluetooth.map { it is TransportState.Connected }.distinctUntilChanged(),
            ) {
                manager.run { mqtt ->
                    if (mqtt != null) {
                        queue.run(mqtt)
                    } else {
                        bluetooth.collectLatest { ble ->
                            if (ble != null) queue.runBle(ble, ConnectionStateRepository.gateway)
                        }
                    }
                }
            }
        }
    }

    internal suspend fun observeBluetooth(link: BarcodeTransport) {
        bluetooth.value = link
        try {
            queue.observeEvents(link)
        } finally {
            bluetooth.compareAndSet(link, null)
        }
    }
}
