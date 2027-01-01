package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DeliveryCoordinatorTest {
    private val pending = MutableStateFlow(1)
    private val enabled = MutableStateFlow(true)
    private val visible = MutableStateFlow(false)
    private val ble = MutableStateFlow(false)
    private val coordinator = DeliveryCoordinator(pending, enabled)
    private var starts = 0
    private var active = 0

    private fun TestScope.start() =
        backgroundScope.launch {
            coordinator.run(visible, ble) {
                starts++
                active++
                try {
                    awaitCancellation()
                } finally {
                    active--
                }
            }
        }

    @Test fun coldStartWithEmptyQueueOrDisabledMqttDoesNotConnect() =
        runTest {
            start()
            pending.value = 0
            assertTrue(coordinator.recover())
            enabled.value = false
            pending.value = 5
            assertTrue(coordinator.recover())
            runCurrent()
            assertEquals(0, starts)
        }

    @Test fun foregroundAndOverlappingWorkersShareOneSession() =
        runTest {
            visible.value = true
            start()
            runCurrent()
            visible.value = false
            advanceTimeBy(1000)
            val first = async { coordinator.recover() }
            val second = async { coordinator.recover() }
            advanceTimeBy(6000)
            first.cancelAndJoin()
            runCurrent()
            assertEquals(1, active)
            visible.value = true
            runCurrent()
            pending.value = 0
            assertTrue(second.await())
            runCurrent()
            assertEquals(1, starts)
            assertEquals(1, active)
            visible.value = false
            advanceTimeBy(5001)
            assertEquals(0, active)
        }

    @Test fun cancelledWorkerStopsDeliveryAndNextWorkerCanResume() =
        runTest {
            start()
            val worker = async { coordinator.recover() }
            runCurrent()
            assertEquals(1, active)
            worker.cancelAndJoin()
            runCurrent()
            assertEquals(0, active)
            val next = async { coordinator.recover() }
            runCurrent()
            assertEquals(2, starts)
            pending.value = 0
            assertTrue(next.await())
            runCurrent()
            assertEquals(0, active)
        }

    @Test fun unavailableBrokerReturnsRetryWithoutClearingPending() =
        runTest {
            start()
            val worker = async { coordinator.recover() }
            advanceTimeBy(90001)
            assertFalse(worker.await())
            assertEquals(1, pending.value)
            assertEquals(0, active)
        }

    @Test fun disablingMqttStopsRecoveryAndKeepsExistingBleServiceAvailable() =
        runTest {
            start()
            val worker = async { coordinator.recover() }
            runCurrent()
            ble.value = true
            runCurrent()
            enabled.value = false
            assertTrue(worker.await())
            runCurrent()
            assertEquals(1, starts)
            assertEquals(1, active)
            pending.value = 0
            runCurrent()
            assertEquals(0, active)
        }
}
