package org.bkkz.keyence_btreader.data.transport.mqtt

import com.google.gson.JsonObject
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord

fun interface MqttPayloadEncoder {
    fun encode(
        record: BarcodeLogRecord,
        readerId: String,
    ): ByteArray
}

object ThingsBoardPayloadEncoder : MqttPayloadEncoder {
    override fun encode(
        record: BarcodeLogRecord,
        readerId: String,
    ): ByteArray {
        val sourceId = record.readerIdSnapshot ?: readerId
        val values =
            JsonObject().apply {
                addProperty("barcode_data", record.barcode)
                addProperty("reader_id", sourceId)
                addProperty("msg_id", "$sourceId-${record.id.toString().padStart(6, '0')}")
            }
        return JsonObject()
            .apply {
                addProperty("ts", record.scannedTimeStamp)
                add("values", values)
            }.toString()
            .encodeToByteArray()
    }
}
