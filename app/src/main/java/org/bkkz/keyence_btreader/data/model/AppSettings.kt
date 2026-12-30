package org.bkkz.keyence_btreader.data.model

import org.bkkz.keyence_btreader.utils.InputMode

data class AppSettings(
    val inputMode: InputMode = InputMode.KEYENCE,
    val mqtt: MqttConfig = MqttConfig(),
)
