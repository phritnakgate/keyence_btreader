package org.bkkz.keyence_btreader.presentation

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.MqttStatus
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.databinding.ActivityMainBinding
import org.bkkz.keyence_btreader.presentation.log_screen.LogScreenActivity
import org.bkkz.keyence_btreader.presentation.settings.SettingsActivity
import org.bkkz.keyence_btreader.presentation.state.MainUiState
import org.bkkz.keyence_btreader.utils.BluetoothAccess
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.settingsDataStore

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels {
        viewModelFactory {
            initializer {
                MainViewModel(
                    BarcodeRepository(AppDatabase.getDatabase(applicationContext).barcodeDao()),
                    SettingsRepository(applicationContext.settingsDataStore),
                )
            }
        }
    }

    private var currentAccess = BluetoothAccess.DENIED
    private var askedForBluetooth = false
    private val requestBluetooth =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) showPermissionMessage()
        }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                intent.getStringExtra("EXTRA_BARCODE_DATA")?.let(viewModel::onScan)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        setupEvents()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect(::render)
            }
        }
        askedForBluetooth = savedInstanceState?.getBoolean("askedBluetooth") ?: false
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val mode = viewModel.state.map { it.inputMode }.distinctUntilChanged()
                combine(bluetoothAccess(), mode) { access, input -> access to input }
                    .collect { (access, input) ->
                        currentAccess = access
                        binding.txtviewBtdevice.showBluetoothState(viewModel.state.value.transportState, access)
                        val state = viewModel.state.value
                        binding.gatewayState.showGateway(state.transportState, access, state.gateway)
                        if (input != InputMode.KEYENCE) return@collect
                        when (access) {
                            BluetoothAccess.DENIED -> {
                                if (!askedForBluetooth &&
                                    !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
                                ) {
                                    askedForBluetooth = true
                                    requestBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                }
                            }

                            BluetoothAccess.UNSUPPORTED -> {
                                Unit
                            }

                            BluetoothAccess.DISABLED, BluetoothAccess.READY -> {
                                ScannerService.start(this@MainActivity)
                            }
                        }
                    }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("askedBluetooth", askedForBluetooth)
        super.onSaveInstanceState(outState)
    }

    private fun setupEvents() =
        with(binding) {
            modeKeyence.setOnClickListener { viewModel.selectMode(InputMode.KEYENCE) }
            modeManual.setOnClickListener { viewModel.selectMode(InputMode.MANUAL) }
            edttxtBarcode.doAfterTextChanged { value ->
                val text = value.toString()
                if (text != viewModel.state.value.barcode) viewModel.onDraftChanged(text)
            }
            edttxtBarcode.setOnEditorActionListener { _, action, event ->
                when {
                    event != null && (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) viewModel.sendManualBarcode()
                        true
                    }

                    action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE -> {
                        viewModel.sendManualBarcode()
                        true
                    }

                    else -> {
                        false
                    }
                }
            }
            btnSend.setOnClickListener { viewModel.sendManualBarcode() }
            btnOpenSettings.setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            btnOpenLog.setOnClickListener { startActivity(Intent(this@MainActivity, LogScreenActivity::class.java)) }
        }

    private fun render(state: MainUiState) =
        with(binding) {
            modeManual.isEnabled = !state.busy && state.inputMode != null
            modeKeyence.isEnabled = modeManual.isEnabled
            if (!state.switchingMode && state.inputMode != null) {
                inputModes.check(if (state.manual) R.id.mode_manual else R.id.mode_keyence)
            }
            edttxtBarcode.isEnabled = state.manual && !state.busy
            edttxtBarcode.setHint(if (state.manual) R.string.barcode_manual_hint else R.string.barcode_hint)
            if (edttxtBarcode.text.toString() != state.barcode) {
                edttxtBarcode.setText(state.barcode)
                edttxtBarcode.setSelection(state.barcode.length)
            }
            btnSend.isVisible = state.manual
            btnSend.isEnabled = !state.busy && state.manualDraft.isNotBlank()
            btnSend.setText(if (state.isSaving) R.string.saving_barcode else R.string.send_barcode)
            inputFeedback.isVisible = state.error != null || state.queued
            inputFeedback.setText(state.error ?: R.string.barcode_queued)
            inputFeedback.setTextColor(if (state.error == null) Color.rgb(24, 105, 64) else Color.rgb(164, 32, 32))
            txtviewBtdevice.showBluetoothState(state.transportState, currentAccess)
            gatewayState.showGateway(state.transportState, currentAccess, state.gateway)
            mqttStatus.setText(
                when (state.mqtt) {
                    MqttStatus.DISABLED -> R.string.mqtt_off
                    MqttStatus.DISCONNECTED -> R.string.mqtt_disconnected
                    MqttStatus.CONNECTING -> R.string.mqtt_connecting
                    MqttStatus.CONNECTED -> R.string.mqtt_connected
                    MqttStatus.RECONNECTING -> R.string.mqtt_reconnecting
                    MqttStatus.ERROR -> R.string.mqtt_error
                },
            )
            pendingCount.text =
                if (state.pendingCountFailed) {
                    getString(R.string.pending_unavailable)
                } else {
                    state.pendingCount?.let { getString(R.string.pending_records, it) }
                }
        }

    private fun showPermissionMessage() {
        Toast.makeText(this, R.string.bt_permission_denied, Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        val filter =
            IntentFilter().apply {
                addAction("ACTION_BARCODE_SCANNED")
            }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(receiver)
        super.onStop()
    }
}
