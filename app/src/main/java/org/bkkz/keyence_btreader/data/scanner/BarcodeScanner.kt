package org.bkkz.keyence_btreader.data.scanner

interface BarcodeScanner {
    fun start(onScanned: (String) -> Unit)

    fun stop()
}
