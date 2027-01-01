package org.bkkz.keyence_btreader.service

import com.google.gson.JsonParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.network.NetworkState
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.repository.MemoryDao
import org.bkkz.keyence_btreader.data.repository.MqttConnectionSettings
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttSession
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttTransport
import org.bkkz.keyence_btreader.data.transport.mqtt.ThingsBoardPayloadEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MqttDeliveryTest {
    private val dao = MemoryDao()
    private val repository = BarcodeRepository(dao)
    private val config = MqttConfig(enabled = true, readerId = "C-01", topic = "test", host = "test.invalid", connectionTimeoutSeconds = 1)

    private fun snapshot(value: MqttConfig) = MqttConnectionSettings(value) { MqttCredentials() }

    private val settings = MutableStateFlow(snapshot(config))
    private val network = MutableStateFlow<NetworkState>(NetworkState.Unavailable)
    private val messages = mutableListOf<String>()
    private var stall = false
    private var bleSelections = 0
    private val bleWrites = mutableListOf<Int>()
    private val ble =
        object : BarcodeTransport {
            override val type = TransportType.BLE
            override val state = MutableStateFlow<TransportState>(TransportState.Connected("ESP"))
            override val events = emptyFlow<TransportEvent>()

            override suspend fun connect() = Unit

            override fun disconnect() = Unit

            override suspend fun send(record: BarcodeLogRecord): SendResult {
                bleWrites.add(record.id)
                return SendResult.AwaitingAck
            }
        }
    private val manager =
        MqttConnectionManager(settings, network, {}) { current ->
            MqttTransport(current.config, ThingsBoardPayloadEncoder, current.loadCredentials) { _, _ ->
                object : MqttSession {
                    override suspend fun connect(credentials: MqttCredentials) = Unit

                    override suspend fun publish(payload: ByteArray) {
                        messages.add(payload.decodeToString())
                        if (stall) awaitCancellation()
                    }

                    override fun close() = Unit
                }
            }
        }

    private suspend fun runDelivery(now: () -> Long) {
        val queue = BarcodeQueueProcessor(repository, { _, reason -> error(reason) }, { throw it }, now = now)
        manager.run {
            if (it == null) bleSelections++
            queue.run(it ?: ble)
        }
    }

    @Test fun offlineToConnectedPublishesStoredScanOnceWithoutBluetooth() =
        runTest {
            val barcode = "00:ทดสอบ\n\"A\"\\B"
            repository.saveBarcode(barcode)
            val timestamp = repository.getPendingRecord(1)!!.scannedTimeStamp
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(5000)
            assertTrue(messages.isEmpty())
            assertEquals(0, dao.status(1))
            network.value = NetworkState.Available(1)
            runCurrent()
            assertEquals(2, dao.status(1))
            network.value = NetworkState.Available(2)
            advanceTimeBy(9000)
            val json = JsonParser.parseString(messages.single()).asJsonObject
            assertEquals(timestamp, json.get("ts").asLong)
            val values = json.getAsJsonObject("values")
            assertEquals(barcode, values.get("barcode_data").asString)
            assertEquals("C-01", values.get("reader_id").asString)
            assertEquals("C-01-000001", values.get("msg_id").asString)
            assertEquals(0, bleSelections)
            job.cancelAndJoin()
        }

    @Test fun timeoutAndRouteChangeDoNotImmediatelyDuplicate() =
        runTest {
            repository.saveBarcode("DUMMY")
            network.value = NetworkState.Available(1)
            stall = true
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(2000)
            stall = false
            network.value = NetworkState.Available(2)
            advanceTimeBy(10000)
            assertEquals(1, messages.size)
            assertEquals(0, dao.status(1))
            advanceTimeBy(25000)
            assertEquals(2, messages.size)
            assertEquals(messages.first(), messages.last())
            assertEquals(2, dao.status(1))
            job.cancelAndJoin()
        }

    @Test fun disablingWhilePublishingCancelsWorkerBeforeBleSelection() =
        runTest {
            repository.saveBarcode("DUMMY")
            network.value = NetworkState.Available(1)
            stall = true
            val job = launch { runDelivery { testScheduler.currentTime } }
            runCurrent()
            settings.value = snapshot(config.copy(enabled = false))
            runCurrent()
            assertEquals(1, bleSelections)
            assertTrue(bleWrites.isEmpty())
            settings.value = snapshot(config)
            advanceTimeBy(10000)
            assertEquals(1, messages.size)
            assertEquals(0, dao.status(1))
            job.cancelAndJoin()
        }

    @Test fun disabledMqttUsesBleAndReenableSkipsUnacknowledgedBleWrite() =
        runTest {
            settings.value = snapshot(config.copy(enabled = false))
            network.value = NetworkState.Available(1)
            repository.saveBarcode("DUMMY")
            val job = launch { runDelivery { testScheduler.currentTime } }
            runCurrent()
            assertEquals(listOf(1), bleWrites)
            assertEquals(1, dao.status(1))
            settings.value = snapshot(config)
            repository.saveBarcode("DUMMY-2")
            advanceTimeBy(6000)
            assertEquals(1, messages.size)
            assertEquals(2, dao.status(2))
            assertEquals(listOf(1), bleWrites)
            job.cancelAndJoin()
        }

    @Test fun qosZeroDoesNotFloodOrClaimBrokerAck() =
        runTest {
            repository.saveBarcode("DUMMY")
            network.value = NetworkState.Available(1)
            settings.value = snapshot(config.copy(qos = 0))
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(60000)
            assertEquals(1, messages.size)
            assertEquals(0, dao.status(1))
            job.cancelAndJoin()
        }
}
