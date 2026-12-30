package org.bkkz.keyence_btreader.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.bkkz.keyence_btreader.data.model.AppSettings
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.MqttAuthType

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
) {
    val settings: Flow<AppSettings> =
        dataStore.data.map { preferences ->
            val mode = InputMode.entries.firstOrNull { it.name == preferences[INPUT_MODE] }
            val auth = MqttAuthType.entries.firstOrNull { it.name == preferences[MQTT_AUTH_TYPE] }
            AppSettings(
                inputMode = mode ?: InputMode.KEYENCE,
                mqtt =
                    MqttConfig(
                        enabled = preferences[MQTT_ENABLED] ?: defaults.enabled,
                        host = preferences[MQTT_HOST] ?: defaults.host,
                        port = preferences[MQTT_PORT] ?: defaults.port,
                        topic = preferences[MQTT_TOPIC] ?: defaults.topic,
                        clientId = preferences[MQTT_CLIENT_ID] ?: defaults.clientId,
                        authType = auth ?: defaults.authType,
                        useTls = preferences[MQTT_USE_TLS] ?: defaults.useTls,
                        qos = preferences[MQTT_QOS] ?: defaults.qos,
                        keepAliveSeconds = preferences[MQTT_KEEP_ALIVE] ?: defaults.keepAliveSeconds,
                        connectionTimeoutSeconds = preferences[MQTT_TIMEOUT] ?: defaults.connectionTimeoutSeconds,
                    ),
            )
        }

    suspend fun setInputMode(mode: InputMode) {
        dataStore.edit { preferences ->
            preferences[INPUT_MODE] = mode.name
        }
    }

    suspend fun setMqttConfig(config: MqttConfig) {
        val normalized =
            config.copy(
                host = config.host.trim(),
                topic = config.topic.trim(),
                clientId = config.clientId.trim(),
            )

        require(!normalized.enabled || normalized.isConfigured) {
            "Invalid MQTT configuration"
        }

        dataStore.edit { preferences ->
            preferences[MQTT_ENABLED] = normalized.enabled
            preferences[MQTT_HOST] = normalized.host
            preferences[MQTT_PORT] = normalized.port
            preferences[MQTT_TOPIC] = normalized.topic
            preferences[MQTT_CLIENT_ID] = normalized.clientId
            preferences[MQTT_AUTH_TYPE] = normalized.authType.name
            preferences[MQTT_USE_TLS] = normalized.useTls
            preferences[MQTT_QOS] = normalized.qos
            preferences[MQTT_KEEP_ALIVE] = normalized.keepAliveSeconds
            preferences[MQTT_TIMEOUT] = normalized.connectionTimeoutSeconds
        }
    }

    private companion object {
        val defaults = MqttConfig()
        val INPUT_MODE = stringPreferencesKey("input_mode")
        val MQTT_ENABLED = booleanPreferencesKey("mqtt_enabled")
        val MQTT_HOST = stringPreferencesKey("mqtt_host")
        val MQTT_PORT = intPreferencesKey("mqtt_port")
        val MQTT_TOPIC = stringPreferencesKey("mqtt_topic")
        val MQTT_CLIENT_ID = stringPreferencesKey("mqtt_client_id")
        val MQTT_AUTH_TYPE = stringPreferencesKey("mqtt_auth_type")
        val MQTT_USE_TLS = booleanPreferencesKey("mqtt_use_tls")
        val MQTT_QOS = intPreferencesKey("mqtt_qos")
        val MQTT_KEEP_ALIVE = intPreferencesKey("mqtt_keep_alive")
        val MQTT_TIMEOUT = intPreferencesKey("mqtt_timeout")
    }
}
