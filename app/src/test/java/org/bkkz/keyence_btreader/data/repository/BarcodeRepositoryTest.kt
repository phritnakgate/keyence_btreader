package org.bkkz.keyence_btreader.data.repository

import kotlinx.coroutines.test.runTest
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
}
