package org.bkkz.keyence_btreader.data.model

import org.bkkz.keyence_btreader.utils.MqttAuthType

data class MqttConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 1883,
    val topic: String = "",
    val clientId: String = "",
    val authType: MqttAuthType = MqttAuthType.NONE,
    val useTls: Boolean = false,
    val qos: Int = 1,
    val keepAliveSeconds: Int = 60,
    val connectionTimeoutSeconds: Int = 10,
    val readerId: String = "",
) {
    fun normalized() =
        copy(
            host = host.trim(),
            topic = topic.trim(),
            clientId = clientId.trim(),
            readerId = readerId.trim(),
        )
}

data class MqttCredentials(
    val username: String = "",
    val password: String = "",
    val token: String = "",
) {
    override fun toString() = "MqttCredentials(redacted)"

    fun forAuth(type: MqttAuthType) =
        when (type) {
            MqttAuthType.NONE -> MqttCredentials()
            MqttAuthType.USERNAME_PASSWORD -> copy(token = "")
            MqttAuthType.ACCESS_TOKEN -> MqttCredentials(token = token.trim())
        }
}
