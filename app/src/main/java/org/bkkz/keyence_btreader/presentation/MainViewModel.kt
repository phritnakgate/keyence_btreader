package org.bkkz.keyence_btreader.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.ConnectionStateRepository
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.presentation.state.MainUiState
import org.bkkz.keyence_btreader.utils.InputMode
import java.io.IOException

class MainViewModel(
    private val repository: BarcodeRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val ui = MutableStateFlow(MainUiState())
    val state = ui.asStateFlow()

    init {
        viewModelScope.launch {
            ConnectionStateRepository.bluetooth.collect { link -> ui.update { it.copy(transportState = link) } }
        }
        viewModelScope.launch {
            ConnectionStateRepository.gateway.collect { gateway -> ui.update { it.copy(gateway = gateway) } }
        }
        viewModelScope.launch {
            ConnectionStateRepository.mqtt.collect { status -> ui.update { it.copy(mqtt = status) } }
        }
        viewModelScope.launch {
            repository
                .observePendingCount()
                .distinctUntilChanged()
                .catch { error ->
                    if (error !is android.database.sqlite.SQLiteException && error !is IOException) throw error
                    ui.update { it.copy(pendingCount = null, pendingCountFailed = true) }
                }.collect { count -> ui.update { it.copy(pendingCount = count, pendingCountFailed = false) } }
        }
        viewModelScope.launch {
            settings.settings
                .map { it.inputMode }
                .distinctUntilChanged()
                .retryWhen { cause, _ ->
                    if (cause !is IOException) return@retryWhen false
                    ui.update { it.copy(error = R.string.mode_read_failed) }
                    delay(2000)
                    true
                }.collect { mode ->
                    ui.update {
                        if (mode != it.inputMode || it.error == R.string.mode_read_failed) {
                            it.copy(inputMode = mode, error = null, queued = false)
                        } else {
                            it
                        }
                    }
                }
        }
    }

    fun selectMode(mode: InputMode) {
        if (ui.value.busy || ui.value.inputMode == mode) return
        ui.update { it.copy(switchingMode = true, error = null, queued = false) }
        viewModelScope.launch {
            try {
                settings.setInputMode(mode)
                ui.update { it.copy(inputMode = mode) }
            } catch (error: IOException) {
                ui.update { it.copy(error = R.string.mode_save_failed) }
            } finally {
                ui.update { it.copy(switchingMode = false) }
            }
        }
    }

    fun onScan(barcode: String) {
        // A delayed scanner broadcast must never replace a manual draft.
        ui.update { it.copy(lastScan = barcode) }
    }

    fun onDraftChanged(value: String) {
        ui.update {
            if (it.manual && !it.busy) it.copy(manualDraft = value, error = null, queued = false) else it
        }
    }

    fun sendManualBarcode() {
        val current = ui.value
        if (!current.manual || current.busy) return
        val raw = current.manualDraft
        if (raw.isBlank() || '\n' in raw || '\r' in raw) {
            ui.update { it.copy(error = R.string.invalid_barcode, queued = false) }
            return
        }

        ui.update { it.copy(isSaving = true, error = null, queued = false) }
        viewModelScope.launch {
            try {
                repository.saveBarcode(raw.trim(), settings.readerIdForScan())
                ui.update { it.copy(manualDraft = "", queued = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ui.update { it.copy(error = R.string.manual_save_failed) }
            } finally {
                ui.update { it.copy(isSaving = false) }
            }
        }
    }
}
