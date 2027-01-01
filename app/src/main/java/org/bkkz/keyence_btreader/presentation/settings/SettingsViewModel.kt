package org.bkkz.keyence_btreader.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttConfigValidator
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import java.io.IOException

class SettingsViewModel(
    private val settings: SettingsRepository,
) : ViewModel() {
    enum class SaveState { LOADING, READY, SAVING, SAVED, LOAD_FAILED, SAVE_FAILED }

    val gateway = ConnectionStateRepository.gateway
    val bluetooth = ConnectionStateRepository.bluetooth
    private val status = MutableStateFlow(SaveState.LOADING)
    val state = status.asStateFlow()
    var config = MqttConfig()
        private set

    var draft = MqttCredentials()
    var credentialsUnavailable = false
        private set

    init {
        load()
    }

    fun load() {
        status.value = SaveState.LOADING
        viewModelScope.launch {
            try {
                config = settings.settings.first().mqtt
                try {
                    draft = settings.loadCredentials()
                } catch (_: IOException) {
                    credentialsUnavailable = true
                }
                status.value = SaveState.READY
            } catch (_: IOException) {
                status.value = SaveState.LOAD_FAILED
            }
        }
    }

    fun save(
        value: MqttConfig,
        credentials: MqttCredentials,
    ): Set<MqttConfigValidator.Field> {
        val errors = MqttConfigValidator.errors(value, credentials)
        if (errors.isNotEmpty() || status.value == SaveState.SAVING) return errors
        status.value = SaveState.SAVING
        viewModelScope.launch {
            try {
                settings.setMqttConfig(value, credentials)
                config = value.normalized()
                draft = credentials.forAuth(config.authType)
                credentialsUnavailable = false
                status.value = SaveState.SAVED
            } catch (_: IOException) {
                status.value = SaveState.SAVE_FAILED
            } catch (_: IllegalArgumentException) {
                status.value = SaveState.SAVE_FAILED
            }
        }
        return errors
    }

    fun clearResult() {
        if (status.value == SaveState.SAVED || status.value == SaveState.SAVE_FAILED) status.value = SaveState.READY
    }
}
