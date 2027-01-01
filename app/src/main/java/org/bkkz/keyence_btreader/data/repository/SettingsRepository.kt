package org.bkkz.keyence_btreader.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.data.model.AppSettings
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttConfigValidator
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.security.CredentialCipher
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.MqttAuthType
import java.io.IOException

class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: CredentialCipher = CredentialCipher(),
) {
    val settings: Flow<AppSettings> =
        dataStore.data.map(::readSettings)

    // A settings read failure must not discard a scan. MQTT can bind the ID before publishing.
    suspend fun readerIdForScan(): String? =
        try {
            settings.first().mqtt.readerId.trim().ifEmpty { null }
        } catch (_: IOException) {
            null
        }

    // Bind credentials to the same DataStore snapshot as the broker, including token-only edits.
    internal val mqttConnections =
        dataStore.data
            .distinctUntilChangedBy { it.toMutablePreferences().apply { remove(INPUT_MODE) } }
            .map { snapshot ->
                MqttConnectionSettings(readSettings(snapshot).mqtt) { loadCredentials(snapshot) }
            }

    private fun readSettings(preferences: Preferences): AppSettings {
        val mode = InputMode.entries.firstOrNull { it.name == preferences[INPUT_MODE] }
        val auth = MqttAuthType.entries.firstOrNull { it.name == preferences[MQTT_AUTH_TYPE] }
        return AppSettings(
            inputMode = mode ?: InputMode.KEYENCE,
            mqtt =
                MqttConfig(
                    enabled = preferences[MQTT_ENABLED] ?: defaults.enabled,
                    readerId = preferences[MQTT_READER_ID].orEmpty(),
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

    // Scanner and main screen observers never need to decrypt credentials.
    suspend fun loadCredentials(): MqttCredentials = loadCredentials(dataStore.data.first())

    private suspend fun loadCredentials(preferences: Preferences): MqttCredentials =
        withContext(Dispatchers.IO) {
            fun read(key: Preferences.Key<ByteArray>) = preferences[key]?.let { cipher.decrypt(key.name, it) }.orEmpty()

            MqttCredentials(read(USERNAME), read(PASSWORD), read(TOKEN))
        }

    suspend fun setMqttConfig(
        config: MqttConfig,
        credentials: MqttCredentials = MqttCredentials(),
    ) {
        require(MqttConfigValidator.errors(config, credentials).isEmpty()) { "Invalid MQTT configuration" }
        val normalized = config.normalized()
        val active = credentials.forAuth(config.authType)
        val encrypted =
            withContext(Dispatchers.IO) {
                mapOf(USERNAME to active.username, PASSWORD to active.password, TOKEN to active.token)
                    .mapValues { (key, value) -> if (value.isEmpty()) null else cipher.encrypt(key.name, value) }
            }

        dataStore.edit { preferences ->
            encrypted.forEach { (key, value) ->
                if (value == null) preferences.remove(key) else preferences[key] = value
            }
            preferences[MQTT_READER_ID] = normalized.readerId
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
        val MQTT_READER_ID = stringPreferencesKey("mqtt_reader_id")
        val USERNAME = byteArrayPreferencesKey("mqtt_username_encrypted")
        val PASSWORD = byteArrayPreferencesKey("mqtt_password_encrypted")
        val TOKEN = byteArrayPreferencesKey("mqtt_token_encrypted")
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

internal class MqttConnectionSettings(
    val config: MqttConfig,
    val loadCredentials: suspend () -> MqttCredentials,
)
