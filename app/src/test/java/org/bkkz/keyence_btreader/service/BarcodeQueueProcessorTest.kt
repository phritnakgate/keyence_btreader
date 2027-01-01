package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.MemoryDao
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BarcodeQueueProcessorTest {
    private val dao = MemoryDao().apply { add(1) }
    private val link = TestLink()
    private val failures = mutableListOf<String>()
    private val errors = mutableListOf<Exception>()

    private fun TestScope.processor() =
        BarcodeQueueProcessor(
            BarcodeRepository(dao),
            { _, reason -> failures.add(reason) },
            { errors.add(it) },
            { failures.add(it) },
            now = { testScheduler.currentTime },
        )

    private fun TestScope.start() =
        backgroundScope.launch {
            val processor = processor()
            launch { processor.observeEvents(link) }
            processor.run(link)
        }

    @Test fun offlineRecordsWaitForConnectionAndRetryUntilAcknowledged() =
        runTest {
            link.disconnect()
            start()
            advanceTimeBy(2000)
            assertTrue(link.sent.isEmpty())
            link.connect()
            runCurrent()
            assertEquals(listOf(1), link.sent)
            assertEquals(1, dao.status(1))
            advanceTimeBy(33000)
            assertEquals(listOf(1), link.sent)
            runCurrent()
            assertEquals(listOf(1, 1), link.sent)
            link.emit(TransportEvent.Acknowledged(1))
            advanceTimeBy(10000)
            assertEquals(2, dao.status(1))
            assertEquals(2, link.sent.size)
            assertTrue(errors.isEmpty())
        }

    @Test fun rechecksPendingRowsBetweenWrites() =
        runTest {
            dao.add(2)
            dao.add(3)
            start()
            runCurrent()
            link.emit(TransportEvent.Acknowledged(2))
            advanceTimeBy(5000)
            assertEquals(listOf(1), link.sent)
            link.emit(TransportEvent.Acknowledged(1))
            link.emit(TransportEvent.Acknowledged(1))
            assertEquals(listOf(1), link.sent)
            runCurrent()
            assertEquals(listOf(1, 3), link.sent)
            assertEquals(2, dao.status(2))
        }

    @Test fun disconnectStopsBatchAndCancellationStopsBothLoops() =
        runTest {
            dao.add(2)
            val job = start()
            runCurrent()
            link.disconnect()
            advanceTimeBy(5000)
            job.cancel()
            link.connect()
            link.emit(TransportEvent.Acknowledged(1))
            advanceTimeBy(5000)
            assertEquals(listOf(1), link.sent)
            assertEquals(1, dao.status(1))
            assertEquals(0, dao.status(2))
            assertTrue(errors.isEmpty())
        }

    @Test fun failuresAndUncertainResultsStayPending() =
        runTest {
            link.result = SendResult.Failed("rejected")
            start()
            runCurrent()
            assertEquals(listOf("rejected"), failures)
            for (result in listOf(SendResult.Unknown, SendResult.Unavailable, SendResult.AwaitingAck)) {
                link.result = result
                advanceTimeBy(dao.getRecordById(1).nextRetryAt - testScheduler.currentTime)
                assertEquals(0, dao.status(1))
                runCurrent()
            }
            link.emit(TransportEvent.Failed(1, "LoRa"))
            runCurrent()
            assertEquals(1, dao.status(1))
            assertEquals(listOf("rejected", "LoRa"), failures)
            link.result = SendResult.Confirmed
            advanceTimeBy(25000)
            assertEquals(2, dao.status(1))
        }

    @Test fun ackBeforeSendReturnsDoesNotRegressToSent() =
        runTest {
            link.immediateAck = true
            start()
            advanceTimeBy(9000)
            assertEquals(2, dao.status(1))
            assertEquals(listOf(1), link.sent)
            assertTrue(errors.isEmpty())
        }

    @Test fun transientReadErrorDoesNotKillWorker() =
        runTest {
            dao.failNextRead = true
            start()
            advanceTimeBy(1000)
            assertEquals(1, errors.size)
            assertTrue(link.sent.isEmpty())
            runCurrent()
            assertEquals(listOf(1), link.sent)
        }

    @Test fun gatewayRecoveryResumesWritesAndNeverCountsAsAck() =
        runTest {
            val gateway = MutableStateFlow(GatewayStatus.OFFLINE)
            backgroundScope.launch { processor().runBle(link, gateway) }
            advanceTimeBy(5000)
            assertTrue(link.sent.isEmpty())
            gateway.value = GatewayStatus.ONLINE
            runCurrent()
            assertEquals(listOf(1), link.sent)
            assertEquals(1, dao.status(1))
            gateway.value = GatewayStatus.OFFLINE
            runCurrent()
            gateway.value = GatewayStatus.UNKNOWN
            advanceTimeBy(5000)
            assertEquals(listOf(1), link.sent)
            assertEquals(1, dao.status(1))
        }

    @Test fun largeQueueSkipsHeldRowsAndRetriesInFifoOrder() =
        runTest {
            (2..1000).forEach(dao::add)
            val mqtt =
                TestLink(TransportType.MQTT).apply {
                    result = SendResult.Confirmed
                    rejectFirstBatch = true
                }
            backgroundScope.launch { processor().run(mqtt) }
            runCurrent()
            assertEquals((1..1000).toList(), mqtt.sent)
            assertEquals(0, dao.status(1))
            assertEquals(2, dao.status(1000))
            mqtt.rejectFirstBatch = false
            advanceTimeBy(3001)
            assertEquals((1..50).toList(), mqtt.sent.drop(1000))
            assertEquals(1, dao.getRecordById(1).retryCount)
            assertTrue((1..1000).all { dao.status(it) == 2 })
        }

    @Test fun restartWaitsForLeaseAndNewScanWakesSleepingQueue() =
        runTest {
            val crashed = BarcodeRepository(dao).claimNext(TransportType.MQTT, "A", 0, 60000)!!
            link.result = SendResult.Confirmed
            start()
            advanceTimeBy(1000)
            dao.add(2)
            runCurrent()
            assertEquals(listOf(2), link.sent)
            advanceTimeBy(59000)
            assertEquals(0, dao.status(1))
            runCurrent()
            assertEquals(listOf(2, 1), link.sent)
            BarcodeRepository(dao).reschedule(crashed, "READY", 0, null, "late")
            assertEquals(2, dao.status(1))
        }

    @Test fun competingSendersCannotClaimActiveWrite() =
        runTest {
            val mqtt =
                TestLink(TransportType.MQTT).apply {
                    result = SendResult.Confirmed
                    blockWrite = true
                }
            backgroundScope.launch { processor().run(mqtt) }
            runCurrent()
            start()
            advanceTimeBy(500)
            assertTrue(link.sent.isEmpty())
            assertEquals("IN_FLIGHT", dao.getRecordById(1).deliveryState)
            advanceTimeBy(1000)
            assertEquals(2, dao.status(1))
            assertTrue(link.sent.isEmpty())
        }

    @Test fun retryDelayDoublesAndCapsWithoutDiscardingRow() =
        runTest {
            link.result = SendResult.Failed("busy")
            start()
            for (wait in listOf(3000L, 6000L, 12000L, 24000L, 48000L, 96000L, 192000L, 300000L, 300000L)) {
                runCurrent()
                assertEquals(wait, dao.getRecordById(1).nextRetryAt - testScheduler.currentTime)
                advanceTimeBy(wait)
            }
            link.result = SendResult.Confirmed
            runCurrent()
            assertEquals(2, dao.status(1))
            assertEquals(9, dao.getRecordById(1).retryCount)
        }

    private class TestLink(
        override val type: TransportType = TransportType.BLE,
    ) : BarcodeTransport {
        var blockWrite = false
        var rejectFirstBatch = false
        override val state = MutableStateFlow<TransportState>(TransportState.Connected("ESP"))
        private val incoming = Channel<TransportEvent>(Channel.UNLIMITED)
        override val events = incoming.receiveAsFlow()
        val sent = mutableListOf<Int>()
        var immediateAck = false
        var result: SendResult = SendResult.AwaitingAck

        suspend fun emit(event: TransportEvent) = incoming.send(event)

        override suspend fun connect() {
            state.value = TransportState.Connected("ESP")
        }

        override fun disconnect() {
            state.value = TransportState.Disconnected
        }

        override suspend fun send(record: BarcodeLogRecord): SendResult {
            val recordId = record.id
            assertEquals("00$recordId", record.barcode)
            sent.add(recordId)
            if (blockWrite) kotlinx.coroutines.delay(1000)
            if (rejectFirstBatch && recordId <= 50) return SendResult.Failed("busy")
            if (immediateAck) {
                emit(TransportEvent.Acknowledged(recordId))
                kotlinx.coroutines.yield()
            }
            return result
        }
    }
}
