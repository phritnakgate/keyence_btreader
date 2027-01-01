package org.bkkz.keyence_btreader.service

import com.google.gson.JsonParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    private var bleReady = true
    private var brokerReady = true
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
                    override suspend fun connect(credentials: MqttCredentials) = check(brokerReady)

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
            if (it != null || bleReady) queue.run(it ?: ble)
        }
    }

    @Test fun backgroundWorkerDrainsRoomAfterHomeWithoutBluetoothThenReleasesNetwork() =
        runTest {
            bleReady = false
            val visible = MutableStateFlow(true)
            val delivery = DeliveryCoordinator(repository.observePendingCount(), MutableStateFlow(true))
            backgroundScope.launch {
                delivery.run(visible, MutableStateFlow(false)) { runDelivery { testScheduler.currentTime } }
            }
            repeat(3) { repository.saveBarcode("SCAN-$it") }
            runCurrent()
            visible.value = false
            advanceTimeBy(6000)
            assertEquals(0, network.subscriptionCount.value)
            assertTrue(messages.isEmpty())
            network.value = NetworkState.Available(7)
            val worker = async { delivery.recover() }
            runCurrent()
            assertTrue(worker.await())
            assertEquals(3, messages.size)
            assertTrue((1..3).all { dao.status(it) == 2 })
            assertTrue(bleWrites.isEmpty())
            assertEquals(0, network.subscriptionCount.value)
        }

    @Test fun offlineToConnectedPublishesStoredScanOnceWithoutBluetooth() =
        runTest {
            bleReady = false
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
            assertEquals(1, bleSelections)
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

    @Test fun brokerFailureOnAvailableNetworkUsesBleThenRecoversWithoutResendingAwaitingRow() =
        runTest {
            brokerReady = false
            network.value = NetworkState.Available(1)
            repository.saveBarcode("A")
            repository.saveBarcode("B")
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(4000)
            assertEquals(listOf(1), bleWrites)
            assertTrue(messages.isEmpty())
            brokerReady = true
            advanceTimeBy(1001)
            assertEquals(1, dao.status(1))
            assertEquals(2, dao.status(2))
            assertTrue(messages.single().contains("C-01-000002"))
            repository.acknowledge(1)
            repository.acknowledge(1)
            advanceTimeBy(60000)
            assertEquals(2, dao.status(1))
            assertEquals(1, messages.size)
            job.cancelAndJoin()
        }

    @Test fun offlineWithBleUsesFallbackAndMqttWinsAfterHandover() =
        runTest {
            repository.saveBarcode("A")
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(1000)
            assertEquals(listOf(1), bleWrites)
            network.value = NetworkState.Available(2)
            runCurrent()
            repository.saveBarcode("B")
            runCurrent()
            assertEquals(1, messages.size)
            assertEquals(2, dao.status(2))
            assertEquals(listOf(1), bleWrites)
            job.cancelAndJoin()
        }

    @Test fun qosZeroTimeoutIsNotSuccessAndCannotImmediatelyFailOver() =
        runTest {
            stall = true
            settings.value = snapshot(config.copy(qos = 0))
            network.value = NetworkState.Available(1)
            repository.saveBarcode("A")
            val job = launch { runDelivery { testScheduler.currentTime } }
            advanceTimeBy(2000)
            assertEquals("UNKNOWN", dao.getRecordById(1).deliveryState)
            network.value = NetworkState.Unavailable
            advanceTimeBy(28000)
            assertTrue(bleWrites.isEmpty())
            advanceTimeBy(1001)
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
            assertEquals(2, dao.status(1))
            assertEquals("SENT_UNCONFIRMED", dao.getRecordById(1).deliveryState)
            assertEquals(null, dao.getRecordById(1).reachedGatewayTimestamp)
            job.cancelAndJoin()
        }
}
