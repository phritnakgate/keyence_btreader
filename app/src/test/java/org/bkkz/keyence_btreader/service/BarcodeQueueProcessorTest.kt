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
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecordDao
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BarcodeQueueProcessorTest {
    private val dao = MemoryDao()
    private val link = TestLink()
    private val failures = mutableListOf<String>()
    private val errors = mutableListOf<Exception>()
    private val processor = BarcodeQueueProcessor(BarcodeRepository(dao), link, { failures.add(it) }, { errors.add(it) })

    private fun TestScope.start() = backgroundScope.launch { processor.run() }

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
            advanceTimeBy(4000)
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
            advanceTimeBy(3000)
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
                advanceTimeBy(4000)
                assertEquals(0, dao.status(1))
                runCurrent()
            }
            link.emit(TransportEvent.Failed(1, "LoRa"))
            runCurrent()
            assertEquals(1, dao.status(1))
            assertEquals(listOf("rejected", "LoRa"), failures)
            link.result = SendResult.Confirmed
            advanceTimeBy(5000)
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

    private class TestLink : BarcodeTransport {
        override val type = TransportType.BLE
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

        override suspend fun send(
            recordId: Int,
            barcode: String,
        ): SendResult {
            assertEquals("00$recordId", barcode)
            sent.add(recordId)
            if (immediateAck) {
                emit(TransportEvent.Acknowledged(recordId))
                kotlinx.coroutines.yield()
            }
            return result
        }
    }

    private class MemoryDao : BarcodeLogRecordDao {
        private val rows = mutableMapOf<Int, BarcodeLogRecord>()
        var failNextRead = false

        init {
            add(1)
        }

        fun add(id: Int) {
            rows[id] = BarcodeLogRecord(id, "00$id", 0, 0L)
        }

        fun status(id: Int) = rows.getValue(id).status.toInt()

        override suspend fun getPendingRecords(): List<BarcodeLogRecord> {
            if (failNextRead) {
                failNextRead = false
                error("read failed")
            }
            return rows.values.filter { it.status < 2 }.map { it.copy() }
        }

        override suspend fun getPendingRecordById(id: Int) = rows[id]?.takeIf { it.status < 2 }

        override suspend fun markAsSent(id: Int): Int {
            if (status(id) != 0) return 0
            rows.getValue(id).status = 1
            return 1
        }

        override suspend fun markAsAcknowledged(
            id: Int,
            timestamp: Long,
        ): Int {
            val row = getPendingRecordById(id) ?: return 0
            row.status = 2
            row.reachedGatewayTimestamp = timestamp
            return 1
        }

        override suspend fun insertLogRecord(record: BarcodeLogRecord) = error("unused")

        override suspend fun updateLogRecord(record: BarcodeLogRecord) = error("unused")

        override suspend fun getRecordById(id: Int) = error("unused")

        override fun observePendingCount() = error("unused")

        override fun getAllLogs() = error("unused")

        override suspend fun getRecordsForCsv(
            startDate: Long,
            endDate: Long,
        ) = error("unused")

        override suspend fun clearAllLogs() = error("unused")

        override suspend fun resetPrimaryKey() = error("unused")
    }
}
