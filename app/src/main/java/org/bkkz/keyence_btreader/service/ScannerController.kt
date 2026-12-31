package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.CancellationException
import org.bkkz.keyence_btreader.data.scanner.BarcodeScanner
import org.bkkz.keyence_btreader.utils.InputMode

/** The service serializes mode changes on a background dispatcher. SDK callbacks may arrive on a binder thread. */
class ScannerController(
    private val createScanner: () -> BarcodeScanner,
    private val onBarcode: (String) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    @Volatile private var active: BarcodeScanner? = null

    fun setMode(mode: InputMode) {
        if (mode == InputMode.MANUAL) return stop()
        if (active != null) return

        try {
            val scanner = createScanner()
            active = scanner
            scanner.start { barcode ->
                if (active === scanner && barcode.isNotBlank()) onBarcode(barcode)
            }
        } catch (error: Exception) {
            stop()
            if (error is CancellationException) throw error
            onError(error)
        } catch (error: LinkageError) {
            // A regular Android phone may lack the vendor runtime.
            stop()
            onError(error)
        }
    }

    fun stop() {
        val scanner = active ?: return
        active = null
        try {
            scanner.stop()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            onError(error)
        } catch (error: LinkageError) {
            onError(error)
        }
    }
}
