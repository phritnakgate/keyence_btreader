package org.bkkz.keyence_btreader.data.transport.mqtt

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttConfigValidator
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.utils.MqttAuthType
import kotlin.time.Duration.Companion.milliseconds

/** One configuration per transport. The lifecycle owner calls connect again after a lost session. */
class MqttTransport internal constructor(
    config: MqttConfig,
    private val encoder: MqttPayloadEncoder,
    private val loadCredentials: suspend () -> MqttCredentials,
    private val createSession: (MqttConfig, (MqttSession) -> Unit) -> MqttSession = ::HiveMqttSession,
) : BarcodeTransport {
    constructor(
        config: MqttConfig,
        settings: SettingsRepository,
        encoder: MqttPayloadEncoder,
    ) : this(config, encoder, settings::loadCredentials)

    private val config = config.normalized()
    private val timeoutMs = config.connectionTimeoutSeconds * 1000L
    private val lock = Any()
    private var active: MqttSession? = null
    private val mutableState = MutableStateFlow<TransportState>(TransportState.Disconnected)

    override val type = TransportType.MQTT
    override val readerId = this.config.readerId
    override val sendTimeoutMs = timeoutMs
    override val state = mutableState.asStateFlow()

    // The publish future returns the broker outcome directly. There is no separate application ACK.
    override val events = emptyFlow<TransportEvent>()

    override suspend fun connect() {
        val session =
            synchronized(lock) {
                if (!config.enabled || active != null) return
                createSession(config, ::onLost).also {
                    active = it
                    mutableState.value = TransportState.Connecting
                }
            }
        try {
            val credentials = if (config.authType == MqttAuthType.NONE) MqttCredentials() else loadCredentials()
            if (MqttConfigValidator.errors(config, credentials).isNotEmpty()) {
                finish(session, TransportState.Error("Invalid MQTT configuration"))
                return
            }
            if (synchronized(lock) { active !== session }) return
            if (withTimeoutOrNull(timeoutMs.milliseconds) { session.connect(credentials) } == null) {
                finish(session, TransportState.Error("MQTT connection timed out"))
                return
            }
            synchronized(lock) {
                if (active === session) mutableState.value = TransportState.Connected(config.host)
            }
        } catch (cancelled: CancellationException) {
            finish(session, TransportState.Disconnected)
            throw cancelled
        } catch (_: Exception) {
            finish(session, TransportState.Error("MQTT connection failed"))
        }
    }

    override suspend fun send(record: BarcodeLogRecord): SendResult {
        val session =
            synchronized(lock) {
                if (mutableState.value !is TransportState.Connected) return SendResult.Unavailable
                active ?: return SendResult.Unavailable
            }
        val payload =
            try {
                encoder.encode(record, config.readerId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return SendResult.Failed("MQTT payload encoding failed")
            }
        currentCoroutineContext().ensureActive()
        if (synchronized(lock) { active !== session }) return SendResult.Unavailable
        return try {
            val completed = withTimeoutOrNull(timeoutMs) { session.publish(payload) }
            // QoS 1/2 complete on PUBACK/PUBCOMP. QoS 0 has no broker acknowledgement.
            when {
                completed == null -> {
                    finish(session, TransportState.Error("MQTT publish timed out"))
                    SendResult.Unknown
                }
                config.qos == 0 -> SendResult.SentUnconfirmed
                else -> SendResult.Confirmed
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            finish(session, TransportState.Error("MQTT publish cancelled"))
            SendResult.Unknown
        } catch (_: Exception) {
            finish(session, TransportState.Error("MQTT publish failed"))
            SendResult.Unknown
        }
    }

    override fun disconnect() {
        val session =
            synchronized(lock) {
                val previous = active
                active = null
                mutableState.value = TransportState.Disconnected
                previous
            }
        session?.close()
    }

    private fun onLost(session: MqttSession) {
        synchronized(lock) {
            if (active !== session) return
            active = null
            mutableState.value = TransportState.Error("MQTT connection lost")
        }
    }

    private fun finish(
        session: MqttSession,
        result: TransportState,
    ) {
        synchronized(lock) {
            if (active !== session) return
            active = null
            mutableState.value = result
        }
        session.close()
    }
}
