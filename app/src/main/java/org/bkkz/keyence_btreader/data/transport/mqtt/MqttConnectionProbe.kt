package org.bkkz.keyence_btreader.data.transport.mqtt

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import kotlin.time.Duration.Companion.seconds

/** Always let HiveMqttSession generate a fresh ID. A probe never owns a queue. */
internal class MqttConnectionProbe(
    private val create: (MqttConfig) -> MqttSession = { HiveMqttSession(it) {} },
) {
    suspend fun test(
        config: MqttConfig,
        credentials: MqttCredentials,
    ): Boolean {
        val session = create(config.normalized().copy(clientId = ""))
        return try {
            withTimeoutOrNull(config.connectionTimeoutSeconds.seconds) {
                session.connect(credentials.forAuth(config.authType))
            } != null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            session.close()
        }
    }
}
