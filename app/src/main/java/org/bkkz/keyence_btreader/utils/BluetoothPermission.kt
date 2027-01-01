package org.bkkz.keyence_btreader.utils

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager

enum class BluetoothAccess {
    UNSUPPORTED,
    DENIED,
    DISABLED,
    READY,
}

object BluetoothPermission {
    fun canScan(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    fun canConnect(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun access(context: Context): BluetoothAccess {
        return try {
            val adapter =
                context.getSystemService(BluetoothManager::class.java)?.adapter
                    ?: return BluetoothAccess.UNSUPPORTED
            when {
                !canConnect(context) -> BluetoothAccess.DENIED
                !adapter.isEnabled -> BluetoothAccess.DISABLED
                else -> BluetoothAccess.READY
            }
        } catch (_: SecurityException) {
            BluetoothAccess.DENIED
        }
    }
}
