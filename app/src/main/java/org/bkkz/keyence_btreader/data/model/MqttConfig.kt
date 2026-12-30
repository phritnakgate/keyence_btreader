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
) {
    val isConfigured: Boolean
        get() =
            host.isNotBlank() &&
                port in 1..65535 &&
                topic.isNotBlank() &&
                '+' !in topic &&
                '#' !in topic &&
                '\u0000' !in topic &&
                qos in 0..2 &&
                keepAliveSeconds in 0..65535 &&
                connectionTimeoutSeconds > 0
}
