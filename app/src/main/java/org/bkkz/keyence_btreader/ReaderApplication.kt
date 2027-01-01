package org.bkkz.keyence_btreader

import android.app.Application
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.network.NetworkMonitor
import org.bkkz.keyence_btreader.data.network.NetworkState
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.MqttStatus
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.service.BarcodeQueueProcessor
import org.bkkz.keyence_btreader.service.MqttConnectionManager
import org.bkkz.keyence_btreader.utils.settingsDataStore

class ReaderApplication : Application() {
    private val bluetooth = MutableStateFlow<BarcodeTransport?>(null)
    private val queue by lazy {
        BarcodeQueueProcessor(
            repository = BarcodeRepository(AppDatabase.getDatabase(this).barcodeDao()),
            onSendFailed = { type, reason ->
                Log.w("Delivery", reason)
                if (type == TransportType.BLE) Toast.makeText(this, R.string.bt_send_failed, Toast.LENGTH_SHORT).show()
            },
            onDeliveryFailed = { reason -> Log.w("Delivery", reason) },
            onError = { error -> Log.e("Delivery", "Queue operation failed", error) },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        val process = ProcessLifecycleOwner.get()
        val monitor = NetworkMonitor(this)
        // MQTT follows foreground visibility. An existing BLE foreground service keeps its lifecycle.
        val visible =
            process.lifecycle.currentStateFlow
                .map { it.isAtLeast(Lifecycle.State.STARTED) }
                .distinctUntilChanged()
        val network = visible.flatMapLatest { if (it) monitor.state else flowOf(NetworkState.Unavailable) }
        val manager =
            MqttConnectionManager(
                SettingsRepository(settingsDataStore).mqttConnections,
                network,
                ConnectionStateRepository::updateMqtt,
            )
        process.lifecycleScope.launch {
            manager.run { mqtt ->
                if (mqtt != null) {
                    queue.run(mqtt)
                } else {
                    // A lifecycle pause is not broker failure. Preserve the existing BLE-only service.
                    val enabled = if (ConnectionStateRepository.mqtt.value == MqttStatus.DISABLED) flowOf(true) else visible
                    enabled.collectLatest { active ->
                        if (active) {
                            bluetooth.collectLatest { ble ->
                                if (ble != null) queue.runBle(ble, ConnectionStateRepository.gateway)
                            }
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
