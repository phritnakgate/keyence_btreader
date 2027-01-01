package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.data.transport.mqtt.ThingsBoardPayloadEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeRepositoryTest {
    private val repository = BarcodeRepository(MemoryDao())

    @Test
    fun saveCreatesOnePendingRecordWithoutScannerOrTransport() =
        runTest {
            val before = System.currentTimeMillis()
            val id = repository.saveBarcode("001:A")
            val record = repository.getPendingRecords().single()

            assertEquals(id, record.id.toLong())
            assertEquals("001:A", record.barcode)
            assertEquals(0, record.status.toInt())
            assertTrue(record.scannedTimeStamp in before..System.currentTimeMillis())
            assertNull(record.reachedGatewayTimestamp)
        }

    @Test
    fun blankInputDoesNotCreateRecords() =
        runTest {
            for (value in listOf("", "  ", "\t\r\n")) {
                val result = runCatching { repository.saveBarcode(value) }
                assertTrue(result.exceptionOrNull() is IllegalArgumentException)
            }
            assertTrue(repository.getPendingRecords().isEmpty())
        }

    @Test
    fun separateSubmissionsOfTheSameBarcodeKeepDistinctIds() =
        runTest {
            val first = repository.saveBarcode("001")
            val second = repository.saveBarcode("001")
            assertTrue(first != second)
            assertEquals(listOf(first, second), repository.getPendingRecords().map { it.id.toLong() })
        }

    @Test
    fun clearingHistoryKeepsPendingAndUnconfirmedRowsAndDoesNotReuseIds() =
        runTest {
            repository.saveBarcode("A")
            repository.saveBarcode("B")
            val first = repository.claimNext(TransportType.MQTT, "A", 0, 1)!!
            val second = repository.claimNext(TransportType.BLE, null, 0, 1)!!
            repository.reschedule(first, "READY", 0, null, null)
            repository.reschedule(second, "AWAITING_ACK", 1, 1, null)
            repository.saveBarcode("C")
            repository.acknowledge(3)
            repository.clearLogs()
            assertEquals(listOf("READY", "AWAITING_ACK"), repository.getPendingRecords().map { it.deliveryState })
            assertEquals(4L, repository.saveBarcode("D"))
        }

    @Test
    fun scanIdentitySurvivesReaderChangesAndLegacyRowsBindOnceBeforePublish() =
        runTest {
            val dao = MemoryDao()
            val writer = BarcodeRepository(dao)
            writer.saveBarcode("A", "OLD")
            writer.saveBarcode("B")
            writer.claimNext(TransportType.MQTT, "NEW", 0, 100)
            writer.claimNext(TransportType.BLE, null, 10, 10)
            assertNull(writer.getPendingRecord(2)!!.readerIdSnapshot)
            writer.claimNext(TransportType.MQTT, "FIRST", 20, 80)
            val restarted = BarcodeRepository(dao)
            for ((id, expected) in listOf(1 to "OLD", 2 to "FIRST")) {
                val row = restarted.claimNext(TransportType.MQTT, "NEW", 100, 100)!!
                assertEquals("MQTT", row.deliveryTransport)
                val payload = ThingsBoardPayloadEncoder.encode(row, "NEW").decodeToString()
                assertTrue(payload.contains("\"reader_id\":\"$expected\""))
                assertTrue(payload.contains("\"msg_id\":\"$expected-00000$id\""))
            }
        }
}
