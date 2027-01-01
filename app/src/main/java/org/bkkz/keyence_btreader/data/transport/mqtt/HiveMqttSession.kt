package org.bkkz.keyence_btreader.data.transport.mqtt

import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
import com.hivemq.client.mqtt.mqtt3.message.connect.Mqtt3Connect
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.utils.MqttAuthType
import java.util.UUID
import java.util.concurrent.TimeUnit

internal interface MqttSession {
    suspend fun connect(credentials: MqttCredentials)

    suspend fun publish(payload: ByteArray)

    fun close()
}

internal class HiveMqttSession(
    private val config: MqttConfig,
    private val onLost: (MqttSession) -> Unit,
) : MqttSession {
    @Volatile private var client: Mqtt3AsyncClient? = null

    @Volatile private var closed = false

    override suspend fun connect(credentials: MqttCredentials) {
        withContext(Dispatchers.IO) {
            val timeout = config.connectionTimeoutSeconds.toLong()
            val builder =
                Mqtt3Client
                    .builder()
                    .identifier(
                        config.clientId.ifBlank {
                            UUID
                                .randomUUID()
                                .toString()
                                .replace("-", "")
                                .take(23)
                        },
                    ).serverHost(config.host.removeSurrounding("[", "]"))
                    .serverPort(config.port)
                    .transportConfig()
                    .socketConnectTimeout(timeout, TimeUnit.SECONDS)
                    .mqttConnectTimeout(timeout, TimeUnit.SECONDS)
                    .applyTransportConfig()
                    .addDisconnectedListener { onLost(this@HiveMqttSession) }
            if (config.useTls) builder.sslWithDefaultConfig()
            val connection = builder.buildAsync()
            val request = connectMessage(credentials)
            client = connection
            check(!closed)
            // A late CONNACK must not leave a live client after cancellation or timeout.
            val pending = connection.connect(request)
            pending.whenComplete { _, error ->
                if (closed && error == null) connection.disconnect()
            }
            pending.thenApply { Unit }.await()
        }
    }

    override suspend fun publish(payload: ByteArray) {
        val message = publishMessage(payload)
        check(!closed)
        checkNotNull(client).publish(message).await()
    }

    override fun close() {
        closed = true
        client?.disconnect()
    }

    internal fun connectMessage(credentials: MqttCredentials): Mqtt3Connect =
        Mqtt3Connect
            .builder()
            .cleanSession(true)
            .keepAlive(config.keepAliveSeconds)
            .simpleAuth(authentication(credentials))
            .build()

    internal fun publishMessage(payload: ByteArray): Mqtt3Publish =
        Mqtt3Publish
            .builder()
            .topic(config.topic)
            .qos(requireNotNull(MqttQos.fromCode(config.qos)))
            .payload(payload)
            .retain(false)
            .build()

    private fun authentication(credentials: MqttCredentials): Mqtt3SimpleAuth? =
        when (config.authType) {
            MqttAuthType.NONE -> {
                null
            }

            MqttAuthType.USERNAME_PASSWORD -> {
                Mqtt3SimpleAuth
                    .builder()
                    .username(credentials.username)
                    .password(credentials.password.toByteArray())
                    .build()
            }

            MqttAuthType.ACCESS_TOKEN -> {
                Mqtt3SimpleAuth.builder().username(credentials.token.trim()).build()
            }
        }
}
