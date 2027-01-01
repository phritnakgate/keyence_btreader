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
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttConfigValidator.Field
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.repository.SettingsRepository
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.ble.discoverUartDevices
import org.bkkz.keyence_btreader.databinding.ActivitySettingsBinding
import org.bkkz.keyence_btreader.presentation.ScannerService
import org.bkkz.keyence_btreader.presentation.bluetoothAccess
import org.bkkz.keyence_btreader.presentation.settings.SettingsViewModel.SaveState
import org.bkkz.keyence_btreader.presentation.showBluetoothState
import org.bkkz.keyence_btreader.presentation.showGateway
import org.bkkz.keyence_btreader.utils.BluetoothAccess
import org.bkkz.keyence_btreader.utils.BluetoothPermission
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.bkkz.keyence_btreader.utils.settingsDataStore
import java.io.IOException
import java.util.Locale

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val model: SettingsViewModel by viewModels {
        viewModelFactory {
            initializer { SettingsViewModel(SettingsRepository(applicationContext.settingsDataStore)) }
        }
    }
    private var credentialsReady = false
    private var formReady = false
    private var authType = MqttAuthType.NONE
    private val authLabels by lazy {
        listOf(R.string.auth_none, R.string.auth_user, R.string.auth_token).map { getString(it) }.toTypedArray()
    }

    private var scanRequested = false
    private var scanDialog: AlertDialog? = null

    private fun missingPermission(): String? =
        when {
            !BluetoothPermission.canConnect(this) -> Manifest.permission.BLUETOOTH_CONNECT
            scanRequested && !BluetoothPermission.canScan(this) -> Manifest.permission.BLUETOOTH_SCAN
            else -> null
        }

    private val appSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (missingPermission() == null) selectDevice() else message(R.string.bt_permission_denied)
        }

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                selectDevice()
            } else if (missingPermission()?.let { shouldShowRequestPermissionRationale(it) } == true) {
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
            scanRequested = savedInstanceState?.getBoolean("scanRequested") ?: false
            selectDevice.setOnClickListener {
                scanRequested = false
                selectDevice()
            }
            scanDevices.setOnClickListener {
                scanRequested = true
                selectDevice()
            }
            retryLoad.setOnClickListener { model.load() }
            disconnect.setOnClickListener { ScannerService.start(this@SettingsActivity, ScannerService.ACTION_DISCONNECT) }
            auth.setSimpleItems(authLabels)
            auth.setOnItemClickListener { _, _, index, _ -> showAuth(MqttAuthType.entries[index]) }
            qos.setSimpleItems(arrayOf("0", "1", "2"))
            toggleAdvanced.setOnClickListener { expand(!advanced.isVisible) }
            saveConfig.setOnClickListener { validateForm(test = false) }
            testConnection.setOnClickListener { validateForm(test = true) }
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
                    combine(model.bluetooth, bluetoothAccess(), model.gateway) { state, access, gateway ->
                        Triple(state, access, gateway)
                    }.collect { (state, access, gateway) ->
                        binding.gatewayState.showGateway(state, access, gateway)
                        binding.scanDevices.isEnabled = access != BluetoothAccess.UNSUPPORTED
                        if (access != BluetoothAccess.READY) scanDialog?.dismiss()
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
        outState.putBoolean("scanRequested", scanRequested)
        if (credentialsReady) model.draft = credentials()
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
            retryLoad.isVisible = state == SaveState.LOAD_FAILED
            if (state == SaveState.LOADING) {
                formMessage.isVisible = false
                return@with
            }
            formMessage.isVisible = state == SaveState.LOAD_FAILED || model.credentialsUnavailable
            if (model.credentialsUnavailable) formMessage.setText(R.string.credentials_unavailable)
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
                readerId.setText(config.readerId)
                tls.isChecked = config.useTls
                authType = config.authType
                clientId.setText(config.clientId)
                qos.setText(String.format(Locale.ROOT, "%d", config.qos), false)
                keepAlive.setText(String.format(Locale.ROOT, "%d", config.keepAliveSeconds))
                timeout.setText(String.format(Locale.ROOT, "%d", config.connectionTimeoutSeconds))
                formReady = true
            }
            if (!credentialsReady || state == SaveState.SAVED) {
                mqttUsername.setText(model.draft.username)
                mqttPassword.setText(model.draft.password)
                deviceToken.setText(model.draft.token)
                credentialsReady = true
            }
            showAuth(authType)
            configForm.isVisible = true
            val editable = state != SaveState.SAVING && state != SaveState.TESTING
            testConnection.isEnabled = editable
            testConnection.setText(if (state == SaveState.TESTING) R.string.mqtt_testing else R.string.mqtt_test)
            if (state == SaveState.TEST_OK || state == SaveState.TEST_FAILED) {
                message(if (state == SaveState.TEST_OK) R.string.mqtt_test_ok else R.string.mqtt_test_failed)
                model.clearResult()
            }
            saveConfig.isEnabled = editable
            authLayout.isEnabled = editable
            mqttUsernameLayout.isEnabled = editable
            mqttPasswordLayout.isEnabled = editable
            deviceTokenLayout.isEnabled = editable
            if (state == SaveState.SAVED || state == SaveState.SAVE_FAILED) {
                message(if (state == SaveState.SAVED) R.string.saved_config else R.string.save_error)
                model.clearResult()
            }
        }

    private fun expand(show: Boolean) {
        binding.advanced.isVisible = show
        binding.toggleAdvanced.setText(if (show) R.string.hide_advanced else R.string.show_advanced)
    }

    private fun showAuth(type: MqttAuthType) =
        with(binding) {
            authType = type
            auth.setText(authLabels[type.ordinal], false)
            mqttUsernameLayout.isVisible = type == MqttAuthType.USERNAME_PASSWORD
            mqttPasswordLayout.isVisible = mqttUsernameLayout.isVisible
            deviceTokenLayout.isVisible = type == MqttAuthType.ACCESS_TOKEN
        }

    private fun credentials() =
        with(binding) {
            MqttCredentials(
                username = mqttUsername.text.toString(),
                password = mqttPassword.text.toString(),
                token = deviceToken.text.toString(),
            )
        }

    private fun validateForm(test: Boolean) =
        with(binding) {
            val config =
                MqttConfig(
                    enabled = mqttEnabled.isChecked,
                    host = host.text.toString(),
                    port = port.text.toString().toIntOrNull() ?: 0,
                    topic = topic.text.toString(),
                    readerId = readerId.text.toString(),
                    clientId = clientId.text.toString(),
                    authType = authType,
                    useTls = tls.isChecked,
                    qos = qos.text.toString().toIntOrNull() ?: -1,
                    keepAliveSeconds = keepAlive.text.toString().toIntOrNull() ?: -1,
                    connectionTimeoutSeconds = timeout.text.toString().toIntOrNull() ?: 0,
                )
            val errors = if (test) model.testConnection(config, credentials()) else model.save(config, credentials())
            if (errors.any { it == Field.QOS || it == Field.KEEP_ALIVE || it == Field.TIMEOUT }) expand(true)
            var first: View? = null

            fun showError(
                field: Field,
                layout: TextInputLayout,
                error: Int,
            ) {
                layout.error = if (field in errors) getString(error) else null
                if (field in errors && first == null) first = layout.editText
            }
            showError(Field.HOST, hostLayout, R.string.invalid_host)
            showError(Field.PORT, portLayout, R.string.invalid_port)
            showError(Field.TOPIC, topicLayout, R.string.invalid_topic)
            showError(Field.READER_ID, readerIdLayout, R.string.invalid_reader_id)
            showError(Field.USERNAME, mqttUsernameLayout, R.string.invalid_username)
            showError(Field.PASSWORD, mqttPasswordLayout, R.string.invalid_password)
            showError(Field.TOKEN, deviceTokenLayout, R.string.invalid_token)
            showError(Field.QOS, qosLayout, R.string.invalid_qos)
            showError(Field.KEEP_ALIVE, keepAliveLayout, R.string.invalid_keep)
            showError(Field.TIMEOUT, timeoutLayout, R.string.invalid_timeout)
            first?.requestFocus()
            Unit
        }

    @SuppressLint("MissingPermission")
    private fun selectDevice() {
        if (BluetoothPermission.access(this) == BluetoothAccess.UNSUPPORTED) return message(R.string.bt_missing)
        missingPermission()?.let {
            permission.launch(it)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return message(R.string.bt_missing)
        try {
            if (!adapter.isEnabled) {
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return
            }
            if (scanRequested) return scanNearby(adapter)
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

    private fun scanNearby(adapter: BluetoothAdapter) {
        if (scanDialog != null) return
        val addresses = mutableListOf<String>()
        val labels = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        var scan: Job? = null
        val dialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.scanning_devices)
                .setAdapter(labels) { _, index ->
                    ScannerService.start(this, ScannerService.ACTION_CONNECT, addresses[index])
                }.setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener {
                    scan?.cancel()
                    scanDialog = null
                }.show()
        scanDialog = dialog
        scan =
            lifecycleScope.launch {
                try {
                    withTimeoutOrNull(10_000L) {
                        adapter.discoverUartDevices().collect { device ->
                            if (device.address !in addresses) {
                                addresses.add(device.address)
                                labels.add(device.name?.let { "$it\n${device.address}" } ?: device.address)
                            }
                        }
                    }
                    dialog.setTitle(if (addresses.isEmpty()) R.string.scan_empty else R.string.select_btn)
                } catch (_: SecurityException) {
                    dialog.dismiss()
                    message(R.string.bt_permission_denied)
                } catch (_: IOException) {
                    dialog.dismiss()
                    message(R.string.scan_failed)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    dialog.dismiss()
                    message(R.string.scan_failed)
                }
            }
    }

    override fun onStop() {
        scanDialog?.dismiss()
        super.onStop()
    }

    private fun message(id: Int) {
        Toast.makeText(this, id, Toast.LENGTH_LONG).show()
    }
}
