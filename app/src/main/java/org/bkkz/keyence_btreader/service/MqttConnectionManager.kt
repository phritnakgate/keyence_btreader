package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.network.NetworkState
import org.bkkz.keyence_btreader.data.repository.MqttConnectionSettings
import org.bkkz.keyence_btreader.data.repository.MqttStatus
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttTransport
import org.bkkz.keyence_btreader.data.transport.mqtt.ThingsBoardPayloadEncoder
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

internal class MqttConnectionManager(
    private val settings: Flow<MqttConnectionSettings>,
    private val network: Flow<NetworkState>,
    private val report: (MqttStatus) -> Unit,
    private val create: (MqttConnectionSettings) -> BarcodeTransport = {
        MqttTransport(it.config, encoder = ThingsBoardPayloadEncoder, loadCredentials = it.loadCredentials)
    },
) {
    // null selects BLE only when MQTT was explicitly disabled. Offline MQTT leaves Room pending.
    suspend fun run(deliver: suspend (BarcodeTransport?) -> Unit = {}) {
        settings
            .retryWhen { cause, _ ->
                if (cause !is IOException) return@retryWhen false
                report(MqttStatus.ERROR)
                delay(5.seconds)
                true
            }.collectLatest { snapshot ->
                if (!snapshot.config.enabled) {
                    report(MqttStatus.DISABLED)
                    deliver(null)
                    return@collectLatest
                }
                var attempted = false
                network.collectLatest { route ->
                    if (route is NetworkState.Unavailable) {
                        report(MqttStatus.DISCONNECTED)
                    } else {
                        val link = create(snapshot)
                        try {
                            while (currentCoroutineContext().isActive) {
                                report(if (attempted) MqttStatus.RECONNECTING else MqttStatus.CONNECTING)
                                attempted = true
                                link.connect()
                                if (link.state.value is TransportState.Connected) {
                                    report(MqttStatus.CONNECTED)
                                    coroutineScope {
                                        val sender = launch { deliver(link) }
                                        link.state.first { it !is TransportState.Connected }
                                        sender.cancelAndJoin()
                                    }
                                }
                                report(MqttStatus.ERROR)
                                delay(5.seconds)
                            }
                        } finally {
                            link.disconnect()
                            report(MqttStatus.DISCONNECTED)
                        }
                    }
                }
            }
    }
}
