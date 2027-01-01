package org.bkkz.keyence_btreader.data.transport.ble

import org.bkkz.keyence_btreader.data.transport.TransportEvent
import java.util.UUID

enum class GatewayStatus { UNKNOWN, ONLINE, OFFLINE }

object BleProtocol {
    // Gateway notifications describe the link only. They never acknowledge a barcode.
    fun decodeGateway(value: ByteArray): GatewayStatus? =
        when (value.decodeToString().trim()) {
            "GW:1" -> GatewayStatus.ONLINE
            "GW:0" -> GatewayStatus.OFFLINE
            else -> null
        }

    val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    val RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    const val REQUESTED_MTU = 256

    fun encode(
        recordId: Int,
        barcode: String,
    ): ByteArray = "$recordId:$barcode\n".encodeToByteArray()

    fun decode(value: ByteArray): TransportEvent? {
        val response = value.decodeToString().trim()
        return when {
            response.startsWith("ACK:") -> {
                response.removePrefix("ACK:").toIntOrNull()?.let { TransportEvent.Acknowledged(it) }
            }

            response.startsWith("FAIL:") -> {
                val reason = response.removePrefix("FAIL:")
                TransportEvent.Failed(reason.substringBefore(':').toIntOrNull(), reason)
            }

            else -> {
                null
            }
        }
    }
}
