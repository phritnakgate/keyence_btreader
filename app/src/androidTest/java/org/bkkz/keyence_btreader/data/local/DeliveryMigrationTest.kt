package org.bkkz.keyence_btreader.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryMigrationTest {
    @Test
    fun upgradePreservesQueueHistoryAndSequence() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "delivery-migration-test.db"
        val schema =
            instrumentation.context.assets
                .open("${AppDatabase::class.java.name}/1.json")
                .bufferedReader()
                .use { JSONObject(it.readText()).getJSONObject("database") }
        val table = schema.getJSONArray("entities").getJSONObject(0)
        context.deleteDatabase(name)
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL(table.getString("createSql").replace("${'$'}{TABLE_NAME}", table.getString("tableName")))
                db.execSQL("INSERT INTO BarcodeLog VALUES (7, '001', 0, 100, NULL), (8, '002', 1, 200, NULL), (9, '003', 2, 300, 400)")
                db.version = 1
            }
            val start = System.currentTimeMillis()
            val room = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_1_2).build()
            try {
                runBlocking {
                    val dao = room.barcodeDao()
                    val rows = dao.getRecordsForCsv(0, 500)
                    assertEquals(listOf(7, 8, 9), rows.map { it.id })
                    assertEquals(listOf("001", "002", "003"), rows.map { it.barcode })
                    assertEquals(listOf(100L, 200L, 300L), rows.map { it.scannedTimeStamp })
                    assertEquals(listOf(0, 1, 2), rows.map { it.status.toInt() })
                    assertEquals(listOf("READY", "AWAITING_ACK", "DELIVERED"), rows.map { it.deliveryState })
                    assertTrue(rows.all { it.readerIdSnapshot == null && it.retryCount == 0 })
                    assertEquals(400L, rows.last().reachedGatewayTimestamp)
                    val retry = rows[1].nextRetryAt
                    assertTrue(retry >= start + 30_000)
                    assertEquals(listOf(7), dao.getPendingRecords(retry - 1).map { it.id })
                    assertEquals(listOf(7, 8), dao.getPendingRecords(retry).map { it.id })
                    assertEquals(1, dao.recordAttempt(7, "MQTT", "A", start, start + 10))
                    assertEquals(0, dao.recordAttempt(7, "BLE", null, start, start + 10))
                    assertEquals(1, dao.recordAttempt(7, "MQTT", "B", start + 10, start + 20))
                    assertEquals("A", dao.getRecordById(7).readerIdSnapshot)
                    dao.clearDeliveredLogs()
                    assertEquals(listOf(7, 8), dao.getRecordsForCsv(0, 500).map { it.id })
                    assertEquals(1, dao.complete(8, "DELIVERED", 500))
                    assertEquals(0, dao.recordAttempt(8, "BLE", null, retry, retry + 1))
                    assertNull(dao.getPendingRecordById(8))
                    assertEquals(10L, dao.insertLogRecord(BarcodeLogRecord(barcode = "004", status = 0, scannedTimeStamp = 600)))
                }
            } finally {
                room.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
