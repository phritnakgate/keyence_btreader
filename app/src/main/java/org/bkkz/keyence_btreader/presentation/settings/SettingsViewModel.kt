package org.bkkz.keyence_btreader.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import java.io.IOException

class SettingsViewModel(
    private val settings: SettingsRepository,
) : ViewModel() {
    enum class SaveState { LOADING, READY, SAVING, SAVED, LOAD_FAILED, SAVE_FAILED }

    val bluetooth = ConnectionStateRepository.bluetooth
    private val status = MutableStateFlow(SaveState.LOADING)
    val state = status.asStateFlow()
    var config = MqttConfig()
        private set

    init {
        viewModelScope.launch {
            try {
                config = settings.settings.first().mqtt
                status.value = SaveState.READY
            } catch (_: IOException) {
                status.value = SaveState.LOAD_FAILED
            }
        }
    }

    fun save(value: MqttConfig) {
        if (status.value == SaveState.SAVING) return
        status.value = SaveState.SAVING
        viewModelScope.launch {
            try {
                settings.setMqttConfig(value)
                config = value
                status.value = SaveState.SAVED
            } catch (_: IOException) {
                status.value = SaveState.SAVE_FAILED
            } catch (_: IllegalArgumentException) {
                status.value = SaveState.SAVE_FAILED
            }
        }
    }

    fun clearResult() {
        if (status.value == SaveState.SAVED || status.value == SaveState.SAVE_FAILED) status.value = SaveState.READY
    }
}
