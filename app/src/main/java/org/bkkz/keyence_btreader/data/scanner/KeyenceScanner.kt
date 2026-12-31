package org.bkkz.keyence_btreader.data.scanner

import android.content.Context
import com.keyence.autoid.sdk.SdkStatus
import com.keyence.autoid.sdk.scan.DecodeResult
import com.keyence.autoid.sdk.scan.ScanManager

class KeyenceScanner(
    context: Context,
) : BarcodeScanner,
    ScanManager.DataListener {
    private val appContext = context.applicationContext

    private var scanManager: ScanManager? = null

    @Volatile private var onScanned: ((String) -> Unit)? = null

    override fun start(onScanned: (String) -> Unit) {
        if (scanManager != null) return

        val manager =
            checkNotNull(ScanManager.createScanManager(appContext)) {
                "KEYENCE ScanManager unavailable"
            }
        scanManager = manager
        this.onScanned = onScanned
        var registered = false
        try {
            val status = manager.addDataListener(this)
            registered = status == SdkStatus.SUCCESS
            check(registered) { "KEYENCE listener registration failed: $status" }
        } finally {
            if (!registered) stop()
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
