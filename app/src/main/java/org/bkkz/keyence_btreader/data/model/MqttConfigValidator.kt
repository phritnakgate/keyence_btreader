package org.bkkz.keyence_btreader.data.model

import org.bkkz.keyence_btreader.utils.MqttAuthType
import java.net.URI
import java.net.URISyntaxException

object MqttConfigValidator {
    enum class Field { HOST, PORT, TOPIC, READER_ID, USERNAME, PASSWORD, TOKEN, QOS, KEEP_ALIVE, TIMEOUT }

    fun errors(
        config: MqttConfig,
        credentials: MqttCredentials,
    ): Set<Field> =
        buildSet {
            val value = config.normalized()
            if (value.host.isEmpty()) {
                if (value.enabled) add(Field.HOST)
            } else if (!validHost(value.host)) {
                add(Field.HOST)
            }
            if (value.port !in 1..65535) add(Field.PORT)
            if ((value.enabled && value.topic.isEmpty()) || config.topic.any { it in "+#\r\n\u0000" }) add(Field.TOPIC)
            if (value.enabled && value.readerId.isEmpty()) add(Field.READER_ID)
            if (value.enabled) {
                when (value.authType) {
                    MqttAuthType.NONE -> Unit
                    MqttAuthType.USERNAME_PASSWORD -> {
                        if (credentials.username.isBlank()) add(Field.USERNAME)
                        if (credentials.password.isEmpty()) add(Field.PASSWORD)
                    }
                    MqttAuthType.ACCESS_TOKEN -> if (credentials.token.isBlank()) add(Field.TOKEN)
                }
            }
            if (value.qos !in 0..2) add(Field.QOS)
            if (value.keepAliveSeconds !in 0..65535) add(Field.KEEP_ALIVE)
            if (value.connectionTimeoutSeconds <= 0) add(Field.TIMEOUT)
        }

    // Parsing a URI checks IPv6 syntax without a network lookup.
    private fun validHost(host: String): Boolean {
        if (host.any { it.isWhitespace() || it in "/?#@" }) return false
        val authority = if (':' in host && !host.startsWith('[')) "[$host]" else host
        return try {
            URI("mqtt://$authority").host == authority
        } catch (_: URISyntaxException) {
            false
        }
    }
}
