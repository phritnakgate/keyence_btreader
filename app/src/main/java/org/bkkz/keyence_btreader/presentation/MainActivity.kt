package org.bkkz.keyence_btreader.presentation

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.R
import org.bkkz.keyence_btreader.data.local.AppDatabase
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.presentation.log_screen.LogScreenActivity
import org.bkkz.keyence_btreader.utils.BluetoothStatus

class MainActivity : AppCompatActivity() {
    // UI
    private lateinit var edtBarcode: EditText
    private lateinit var txtDevice: TextView
    private lateinit var btnConnect: Button
    private lateinit var btnLog: Button

    private val requestPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { permissions ->
            if (permissions[Manifest.permission.BLUETOOTH_CONNECT] == true) {
                val serviceIntent = Intent(this, ScannerService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
            } else {
                Toast.makeText(this@MainActivity, "Allow Bluetooth First!", Toast.LENGTH_SHORT)
            }
        }

    private val barcodeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                Log.d("MainActivity", "Broadcast Received")
                when (intent?.action) {
                    "ACTION_BARCODE_SCANNED" -> {
                        val scannedData = intent.getStringExtra("EXTRA_BARCODE_DATA") ?: ""
                        runOnUiThread {
                            edtBarcode.setText(scannedData)
                            edtBarcode.setSelection(edtBarcode.text.length)
                        }
                    }

                    "ACTION_BT_STATUS" -> {
                        val statusMsg = intent.getSerializableExtra("EXTRA_STATUS", BluetoothStatus::class.java)
                        val connectedDeviceName = intent.getStringExtra("EXTRA_DEVICE_NAME")
                        runOnUiThread {
                            if (statusMsg?.isConnected == true) {
                                txtDevice.text = statusMsg?.statusMessage + connectedDeviceName
                                txtDevice.setTextColor(Color.GREEN)
                            } else {
                                txtDevice.text = statusMsg?.statusMessage
                                txtDevice.setTextColor(Color.RED)
                            }
                        }
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        setupData()
        findView()
        setupView()
        setupEvents()

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    private fun setupData() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                ),
            )
        } else {
            val serviceIntent = Intent(this, ScannerService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
        }
    }

    private fun findView() {
        edtBarcode = findViewById(R.id.edttxt_barcode)
        txtDevice = findViewById(R.id.txtview_btdevice)
        btnConnect = findViewById(R.id.btn_select_device)
        btnLog = findViewById(R.id.btn_open_log)
    }

    private fun setupView() {
    }

    @SuppressLint("MissingPermission")
    private fun setupEvents() {
        btnConnect.setOnClickListener {
            if (ScannerService.IS_APP_ON_EMULATOR) {
                txtDevice.text = "Running on emulator"
                txtDevice.setTextColor(Color.GREEN)
                val fakeBarcode = "8850" + (100000..999999).random().toString()
                val intent = Intent("ACTION_BARCODE_SCANNED")
                intent.putExtra("EXTRA_BARCODE_DATA", fakeBarcode)
                intent.setPackage(packageName)
                sendBroadcast(intent)
                lifecycleScope.launch(Dispatchers.IO) {
                    val newRecord =
                        BarcodeLogRecord(
                            barcode = fakeBarcode,
                            status = 0,
                            scannedTimeStamp = System.currentTimeMillis(),
                        )
                    AppDatabase.getDatabase(this@MainActivity).barcodeDao().insertLogRecord(newRecord)
                }
                return@setOnClickListener
            }
            val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
            val pairedDevices = bluetoothManager.adapter?.bondedDevices

            if (pairedDevices.isNullOrEmpty()) {
                Toast.makeText(this, "Please pair device first!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val deviceNames = pairedDevices.map { it.name }.toTypedArray()
            val deviceMacs = pairedDevices.map { it.address }.toTypedArray()

            AlertDialog
                .Builder(this)
                .setTitle("Select Bluetooth Device")
                .setItems(deviceNames) { _, which ->
                    val selectedMac = deviceMacs[which]
                    txtDevice.text = "Connecting..."
                    txtDevice.setTextColor(Color.YELLOW)

                    val connectIntent =
                        Intent(this, ScannerService::class.java).apply {
                            action = "ACTION_CONNECT_ESP"
                            putExtra("EXTRA_MAC_ADDRESS", selectedMac)
                        }
                    ContextCompat.startForegroundService(this, connectIntent)
                }.show()
        }
        btnLog.setOnClickListener {
            val intent = Intent(this@MainActivity, LogScreenActivity::class.java)
            startActivity(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        val filter =
            IntentFilter().apply {
                addAction("ACTION_BARCODE_SCANNED")
                addAction("ACTION_BT_STATUS")
            }
        ContextCompat.registerReceiver(
            this,
            barcodeReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(barcodeReceiver)
        } catch (e: Exception) {
            Log.e("MainActivity", "Unregister failed", e)
        }
    }
}
