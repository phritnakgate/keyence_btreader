package org.bkkz.keyence_btreader.data.transport.mqtt

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttTransportTest {
    private val config = MqttConfig(enabled = true, host = "test.invalid", topic = "test", readerId = "R1")
    private val sessions = mutableListOf<FakeSession>()
    private val encoder = MqttPayloadEncoder { record, reader -> "${record.id}/${record.barcode}/$reader".toByteArray() }

    private fun transport(
        settings: MqttConfig = config,
        payload: MqttPayloadEncoder = encoder,
        credentials: suspend () -> MqttCredentials = { error("Unexpected credential read") },
        setup: FakeSession.() -> Unit = {},
    ) = MqttTransport(settings, payload, credentials) { _, lost ->
        FakeSession(lost).apply(setup).also(sessions::add)
    }

    @Test fun disabledTransportNeverOpensSession() =
        runTest {
            val link = transport(config.copy(enabled = false))
            link.connect()
            assertTrue(sessions.isEmpty())
            assertEquals(SendResult.Unavailable, link.send(BarcodeLogRecord(1, "TEST", 0, 1000L)))
        }

    @Test fun waitsForBrokerBeforeConfirming() =
        runTest {
            val link = transport { publishAction = { delay(100) } }
            link.connect()
            link.connect()
            val send = async { link.send(BarcodeLogRecord(7, "TEST", 0, 1000L)) }
            yield()
            assertFalse(send.isCompleted)
            assertEquals("7/TEST/R1", sessions.single().payload)
            assertEquals(SendResult.Confirmed, send.await())
        }

    @Test fun qosZeroCannotConfirmBrokerReceipt() =
        runTest {
            val link = transport(config.copy(qos = 0))
            link.connect()
            assertEquals(SendResult.SentUnconfirmed, link.send(BarcodeLogRecord(1, "TEST", 0, 1000L)))
        }

    @Test fun timeoutAfterPublishIsUncertain() =
        runTest {
            val link = transport { publishAction = { awaitCancellation() } }
            link.connect()
            assertEquals(SendResult.Unknown, link.send(BarcodeLogRecord(1, "TEST", 0, 1000L)))
            assertTrue(sessions.single().closed)
            assertTrue(link.state.value is TransportState.Error)
        }

    @Test fun connectionTimeoutClosesSession() =
        runTest {
            val link = transport { connectAction = { awaitCancellation() } }
            link.connect()
            assertTrue(sessions.single().closed)
            assertTrue(link.state.value is TransportState.Error)
        }

    @Test fun encodingFailureDoesNotPublish() =
        runTest {
            val link = transport(payload = MqttPayloadEncoder { _, _ -> error("bad input") })
            link.connect()
            assertTrue(link.send(BarcodeLogRecord(1, "TEST", 0, 1000L)) is SendResult.Failed)
            assertEquals(null, sessions.single().payload)
        }

    @Test fun reconnectIgnoresStaleDisconnect() =
        runTest {
            val link = transport()
            link.connect()
            val first = sessions.single()
            first.drop()
            assertEquals(SendResult.Unavailable, link.send(BarcodeLogRecord(1, "TEST", 0, 1000L)))
            link.connect()
            first.drop()
            assertTrue(link.state.value is TransportState.Connected)
            link.disconnect()
            assertTrue(sessions.last().closed)
            assertEquals(TransportState.Disconnected, link.state.value)
        }

    @Test fun connectionErrorDoesNotExposeCredential() =
        runTest {
            val link =
                transport(config.copy(authType = MqttAuthType.ACCESS_TOKEN), credentials = { MqttCredentials(token = "secret") }) {
                    connectAction = { error(it.token) }
                }
            link.connect()
            assertTrue(link.state.value is TransportState.Error)
            assertFalse(
                link.state.value
                    .toString()
                    .contains("secret"),
            )
        }

    @Test fun cancellingConnectClosesSession() =
        runTest {
            val link = transport { connectAction = { awaitCancellation() } }
            val attempt = async { link.connect() }
            yield()
            attempt.cancel()
            attempt.join()
            assertTrue(sessions.single().closed)
            assertEquals(TransportState.Disconnected, link.state.value)
        }

    private class FakeSession(
        private val lost: (MqttSession) -> Unit,
    ) : MqttSession {
        var closed = false
        var payload: String? = null
        var connectAction: suspend (MqttCredentials) -> Unit = {}
        var publishAction: suspend () -> Unit = {}

        override suspend fun connect(credentials: MqttCredentials) = connectAction(credentials)

        override suspend fun publish(payload: ByteArray) {
            this.payload = payload.decodeToString()
            publishAction()
        }

        override fun close() {
            closed = true
        }

        fun drop() = lost(this)
    }
}
