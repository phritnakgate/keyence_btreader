package org.bkkz.keyence_btreader.data.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException

data class NearbyDevice(
    val address: String,
    val name: String?,
)

// The Settings screen requests CONNECT and SCAN before collecting this flow.
@SuppressLint("MissingPermission")
fun BluetoothAdapter.discoverUartDevices() =
    callbackFlow<NearbyDevice> {
        val scanner = bluetoothLeScanner ?: throw IOException("BLE scanner unavailable")
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(BleProtocol.SERVICE_UUID)).build()
        val callback =
            object : ScanCallback() {
                override fun onScanResult(
                    callbackType: Int,
                    result: ScanResult,
                ) {
                    trySend(NearbyDevice(result.device.address, result.scanRecord?.deviceName))
                }

                override fun onScanFailed(errorCode: Int) {
                    close(IOException("BLE scan failed ($errorCode)"))
                }
            }
        scanner.startScan(listOf(filter), ScanSettings.Builder().build(), callback)
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Nearby devices permission was revoked while scanning.
            } catch (_: IllegalStateException) {
                // The Bluetooth adapter was switched off.
            }
        }
    }.flowOn(Dispatchers.IO)
