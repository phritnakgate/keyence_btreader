package org.bkkz.keyence_btreader.presentation.settings

import android.Manifest
import android.annotation.SuppressLint
import android.app.LocaleManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.databinding.ActivitySettingsBinding
import org.bkkz.keyence_btreader.presentation.ScannerService
import org.bkkz.keyence_btreader.presentation.bluetoothAccess
import org.bkkz.keyence_btreader.presentation.settings.SettingsViewModel.SaveState
import org.bkkz.keyence_btreader.presentation.showBluetoothState
import org.bkkz.keyence_btreader.utils.BluetoothAccess
import org.bkkz.keyence_btreader.utils.BluetoothPermission
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.bkkz.keyence_btreader.utils.settingsDataStore
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val model: SettingsViewModel by viewModels {
        viewModelFactory {
            initializer { SettingsViewModel(SettingsRepository(applicationContext.settingsDataStore)) }
        }
    }
    private var formReady = false
    private var authType = MqttAuthType.NONE
    private val authLabels by lazy {
        listOf(R.string.auth_none, R.string.auth_user, R.string.auth_token).map { getString(it) }.toTypedArray()
    }

    private val appSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (BluetoothPermission.canConnect(this)) selectDevice() else message(R.string.bt_permission_denied)
        }

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                selectDevice()
            } else if (shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
                message(R.string.bt_permission_denied)
            } else {
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.bt_allow)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.open_settings) { _, _ ->
                        appSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                    }.show()
            }
        }
    private val enableBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK &&
                BluetoothPermission.access(this) == BluetoothAccess.READY
            ) {
                selectDevice()
            } else {
                message(R.string.bt_disabled)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val pad = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            insets
        }
        with(binding) {
            toolbar.setNavigationOnClickListener { finish() }
            selectDevice.setOnClickListener { selectDevice() }
            disconnect.setOnClickListener { ScannerService.start(this@SettingsActivity, ScannerService.ACTION_DISCONNECT) }
            auth.setSimpleItems(authLabels)
            auth.setOnItemClickListener { _, _, index, _ -> authType = MqttAuthType.entries[index] }
            qos.setSimpleItems(arrayOf("0", "1", "2"))
            toggleAdvanced.setOnClickListener { expand(!advanced.isVisible) }
            saveConfig.setOnClickListener { validateAndSave() }
            if (savedInstanceState?.getBoolean("formReady") == true) {
                formReady = true
                authType = MqttAuthType.valueOf(checkNotNull(savedInstanceState.getString("auth")))
                expand(savedInstanceState.getBoolean("advanced"))
            }
        }
        setupLanguage()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    combine(model.bluetooth, bluetoothAccess()) { state, access -> state to access }
                        .collect { (state, access) ->
                            binding.btState.showBluetoothState(state, access)
                            binding.selectDevice.isEnabled = access != BluetoothAccess.UNSUPPORTED
                            binding.disconnect.isVisible = access == BluetoothAccess.READY &&
                                (state is TransportState.Connected || state == TransportState.Connecting)
                        }
                }
                launch { model.state.collect(::render) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("formReady", formReady)
        outState.putString("auth", authType.name)
        outState.putBoolean("advanced", binding.advanced.isVisible)
        super.onSaveInstanceState(outState)
    }

    private fun setupLanguage() {
        val locales = getSystemService(LocaleManager::class.java)
        val tags = listOf("", "en", "th")
        val names = arrayOf(getString(R.string.system_default), "English", "ภาษาไทย")
        val currentLanguage =
            locales.applicationLocales
                .get(0)
                ?.language
                .orEmpty()
        val index = tags.indexOf(currentLanguage).coerceAtLeast(0)
        // Rebuild the selector from the app locale, not the old dropdown's expanded state.
        binding.languageLayout.isSaveFromParentEnabled = false
        with(binding.language) {
            isSaveEnabled = false
            setSimpleItems(names)
            setText(names[index], false)
            setOnItemClickListener { _, _, position, _ ->
                dismissDropDown()
                clearFocus()
                locales.applicationLocales = LocaleList.forLanguageTags(tags[position])
            }
        }
    }

    private fun render(state: SaveState) =
        with(binding) {
            if (state == SaveState.LOADING) return@with
            formMessage.isVisible = state == SaveState.LOAD_FAILED
            if (state == SaveState.LOAD_FAILED) {
                formMessage.setText(R.string.load_error)
                return@with
            }
            if (!formReady) {
                val config = model.config
                mqttEnabled.isChecked = config.enabled
                host.setText(config.host)
                port.setText(String.format(Locale.ROOT, "%d", config.port))
                topic.setText(config.topic)
                tls.isChecked = config.useTls
                authType = config.authType
                clientId.setText(config.clientId)
                qos.setText(String.format(Locale.ROOT, "%d", config.qos), false)
                keepAlive.setText(String.format(Locale.ROOT, "%d", config.keepAliveSeconds))
                timeout.setText(String.format(Locale.ROOT, "%d", config.connectionTimeoutSeconds))
                formReady = true
            }
            auth.setText(authLabels[authType.ordinal], false)
            configForm.isVisible = true
            saveConfig.isEnabled = state != SaveState.SAVING
            if (state == SaveState.SAVED || state == SaveState.SAVE_FAILED) {
                message(if (state == SaveState.SAVED) R.string.saved_config else R.string.save_error)
                model.clearResult()
            }
        }

    private fun expand(show: Boolean) {
        binding.advanced.isVisible = show
        binding.toggleAdvanced.setText(if (show) R.string.hide_advanced else R.string.show_advanced)
    }

    private fun validateAndSave() =
        with(binding) {
            val broker = host.text.toString().trim()
            val publish = topic.text.toString().trim()
            val enabled = mqttEnabled.isChecked
            val portNumber = port.text.toString().toIntOrNull() ?: 0
            val interval = keepAlive.text.toString().toIntOrNull() ?: -1
            val seconds = timeout.text.toString().toIntOrNull() ?: 0
            var first: View? = null

            fun validate(
                layout: TextInputLayout,
                valid: Boolean,
                error: Int,
            ) {
                layout.error = if (valid) null else getString(error)
                if (!valid && first == null) first = layout.editText
            }
            val validHost =
                broker.isNotBlank() &&
                    broker.none { it.isWhitespace() || it in "/?#@" } &&
                    (':' !in broker || android.net.InetAddresses.isNumericAddress(broker))
            validate(hostLayout, validHost || (!enabled && broker.isEmpty()), R.string.invalid_host)
            validate(portLayout, portNumber in 1..65535, R.string.invalid_port)
            validate(topicLayout, (publish.isNotEmpty() || !enabled) && publish.none { it in "+#\r\n\u0000" }, R.string.invalid_topic)
            if (interval !in 0..65535 || seconds <= 0) expand(true)
            validate(keepAliveLayout, interval in 0..65535, R.string.invalid_keep)
            validate(timeoutLayout, seconds > 0, R.string.invalid_timeout)
            first?.let {
                it.requestFocus()
                return@with
            }
            model.save(
                MqttConfig(
                    enabled = enabled,
                    host = broker,
                    port = portNumber,
                    topic = publish,
                    clientId = clientId.text.toString().trim(),
                    authType = authType,
                    useTls = tls.isChecked,
                    qos = qos.text.toString().toIntOrNull() ?: model.config.qos,
                    keepAliveSeconds = interval,
                    connectionTimeoutSeconds = seconds,
                ),
            )
        }

    @SuppressLint("MissingPermission")
    private fun selectDevice() {
        if (BluetoothPermission.access(this) == BluetoothAccess.UNSUPPORTED) return message(R.string.bt_missing)
        if (!BluetoothPermission.canConnect(this)) {
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return message(R.string.bt_missing)
        try {
            if (!adapter.isEnabled) {
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return
            }
            val devices = adapter.bondedDevices.orEmpty().map { it.address to (it.name ?: it.address) }
            if (devices.isEmpty()) return message(R.string.bt_pair_first)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.select_btn)
                .setItems(devices.map { it.second }.toTypedArray()) { _, index ->
                    ScannerService.start(this, ScannerService.ACTION_CONNECT, devices[index].first)
                }.show()
        } catch (_: SecurityException) {
            message(R.string.bt_permission_denied)
        }
    }

    private fun message(id: Int) {
        Toast.makeText(this, id, Toast.LENGTH_LONG).show()
    }
}
