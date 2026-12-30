package org.bkkz.keyence_btreader.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

object BluetoothPermission {
    fun canConnect(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
}
