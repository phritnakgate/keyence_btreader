package org.bkkz.keyence_btreader.data.scanner

import android.content.Context
import com.keyence.autoid.sdk.scan.DecodeResult
import com.keyence.autoid.sdk.scan.ScanManager

class KeyenceScanner(
    context: Context,
) : BarcodeScanner,
    ScanManager.DataListener {
    private val appContext = context.applicationContext

    private var scanManager: ScanManager? = null
    private var onScanned: ((String) -> Unit)? = null

    override fun start(onScanned: (String) -> Unit) {
        if (scanManager != null) return

        this.onScanned = onScanned

        val manager = ScanManager.createScanManager(appContext)
        scanManager = manager

        try {
            manager.addDataListener(this)
        } catch (error: Exception) {
            stop()
            throw error
        }
    }

    override fun onDataReceived(result: DecodeResult?) {
        val barcode = result?.data ?: return

        if (barcode.isNotEmpty()) {
            onScanned?.invoke(barcode)
        }
    }

    override fun stop() {
        onScanned = null

        val manager = scanManager ?: return
        scanManager = null

        try {
            manager.removeDataListener(this)
        } finally {
            manager.releaseScanManager()
        }
    }
}
