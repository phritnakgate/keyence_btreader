package org.bkkz.keyence_btreader.data.transport.ble

import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleProtocolTest {
    @Test fun encodeOriginalFrame() = assertArrayEquals("123:8850123456789\n".toByteArray(), BleProtocol.encode(123, "8850123456789"))

    @Test fun preserveLeadingZerosAndUtf8() = assertArrayEquals("9:001:ก\n".toByteArray(), BleProtocol.encode(9, "001:ก"))

    @Test fun decodeAck() = assertEquals(TransportEvent.Acknowledged(123), BleProtocol.decode("ACK:123".toByteArray()))

    @Test fun decodeAckWithLineEnding() = assertEquals(TransportEvent.Acknowledged(123), BleProtocol.decode("ACK:123\r\n".toByteArray()))

    @Test fun rejectInvalidAck() {
        listOf("ACK:", "ACK:ABC", "ACK:2147483648", "ACK:1\nACK:2").forEach {
            assertNull(BleProtocol.decode(it.toByteArray()))
        }
    }

    @Test fun decodeFailure() {
        assertEquals(TransportEvent.Failed(123, "123"), BleProtocol.decode("FAIL:123".toByteArray()))
        assertEquals(TransportEvent.Failed(null, "LoRa"), BleProtocol.decode("FAIL:LoRa".toByteArray()))
    }

    @Test fun ignoreEmptyResponse() = assertNull(BleProtocol.decode(byteArrayOf()))

    @Test fun ignoreUnknownCommand() = assertNull(BleProtocol.decode("NACK:123".toByteArray()))
}
