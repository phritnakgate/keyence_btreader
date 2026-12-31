package org.bkkz.keyence_btreader.service

import org.bkkz.keyence_btreader.data.scanner.BarcodeScanner
import org.bkkz.keyence_btreader.utils.InputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerControllerTest {
    private val devices = mutableListOf<TestScanner>()
    private val scans = mutableListOf<String>()
    private val errors = mutableListOf<Throwable>()
    private val controller =
        ScannerController(
            createScanner = { TestScanner().also { devices.add(it) } },
            onBarcode = { scans.add(it) },
            onError = { errors.add(it) },
        )

    @Test
    fun manualDoesNotCreateScanner() {
        controller.setMode(InputMode.MANUAL)
        controller.stop()
        assertTrue(devices.isEmpty())
    }

    @Test
    fun repeatedKeyenceModeRegistersOnceAndPreservesBarcode() {
        repeat(2) { controller.setMode(InputMode.KEYENCE) }
        val device = devices.single()
        device.emit(" ")
        device.emit("001:A")
        assertEquals(1, device.starts)
        assertEquals(listOf("001:A"), scans)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun ignoresLateCallbacksAfterSwitchAndShutdown() {
        controller.setMode(InputMode.KEYENCE)
        val old = devices.single()
        controller.setMode(InputMode.MANUAL)
        old.emit("manual")
        controller.setMode(InputMode.KEYENCE)
        old.emit("stale")
        val current = devices.last()
        current.emit("current")
        controller.stop()
        controller.stop()
        current.emit("stopped")
        assertEquals(listOf("current"), scans)
        assertEquals(listOf(1, 1), devices.map { it.stops })
    }

    @Test
    fun registrationFailureReleasesScannerAndAllowsRetry() {
        val failed = TestScanner(failOnStart = true)
        val working = TestScanner()
        val pending = ArrayDeque(listOf(failed, working))
        val subject = ScannerController({ pending.removeFirst() }, { scans.add(it) }, { errors.add(it) })
        subject.setMode(InputMode.KEYENCE)
        failed.emit("stale")
        assertEquals(1, failed.stops)
        assertEquals(1, errors.size)
        subject.setMode(InputMode.MANUAL)
        subject.setMode(InputMode.KEYENCE)
        working.emit("ok")
        assertEquals(listOf("ok"), scans)
    }

    @Test
    fun missingVendorRuntimeDoesNotCrash() {
        val subject = ScannerController({ throw NoClassDefFoundError("vendor") }, {}, { errors.add(it) })
        subject.setMode(InputMode.KEYENCE)
        subject.setMode(InputMode.MANUAL)
        assertTrue(errors.single() is NoClassDefFoundError)
    }

    private class TestScanner(
        private val failOnStart: Boolean = false,
    ) : BarcodeScanner {
        var starts = 0
        var stops = 0
        lateinit var emit: (String) -> Unit

        override fun start(onScanned: (String) -> Unit) {
            starts++
            emit = onScanned
            check(!failOnStart)
        }

        override fun stop() {
            // Retain the callback to simulate events already dispatched by the SDK.
            stops++
        }
    }
}
