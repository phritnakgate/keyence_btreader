package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.network.NetworkState
import org.bkkz.keyence_btreader.data.repository.MqttConnectionSettings
import org.bkkz.keyence_btreader.data.repository.MqttStatus
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttConnectionProbe
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttSession
import org.bkkz.keyence_btreader.data.transport.mqtt.MqttTransport
import org.bkkz.keyence_btreader.data.transport.mqtt.ThingsBoardPayloadEncoder
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MqttConnectionManagerTest {
    private val config =
        MqttConfig(
            enabled = true,
            host = "test.invalid",
            topic = "test",
            readerId = "R",
            clientId = "live",
            authType = MqttAuthType.ACCESS_TOKEN,
        )
    private val settings = MutableStateFlow(MqttConnectionSettings(config) { MqttCredentials(token = "one") })
    private val network = MutableStateFlow<NetworkState>(NetworkState.Available(1))
    private val states = mutableListOf<MqttStatus>()
    private val sessions = mutableListOf<Session>()
    private val manager =
        MqttConnectionManager(settings, network, states::add) { snapshot ->
            MqttTransport(snapshot.config, ThingsBoardPayloadEncoder, snapshot.loadCredentials) { _, lost ->
                Session(lost).also(sessions::add)
            }
        }

    @Test fun changesRouteAndStopsWhenOffline() =
        runTest {
            val job = launch { manager.run() }
            runCurrent()
            assertEquals(MqttStatus.CONNECTED, states.last())
            network.value = NetworkState.Available(2)
            runCurrent()
            assertTrue(sessions.first().closed)
            assertEquals(2, sessions.size)
            network.value = NetworkState.Unavailable
            runCurrent()
            assertTrue(sessions.last().closed)
            assertEquals(MqttStatus.DISCONNECTED, states.last())
            network.value = NetworkState.Available(3)
            runCurrent()
            assertEquals(MqttStatus.CONNECTED, states.last())
            job.cancelAndJoin()
            assertTrue(sessions.last().closed)
        }

    @Test fun credentialOnlyChangeAndDisableReplaceSession() =
        runTest {
            val job = launch { manager.run() }
            runCurrent()
            settings.value = MqttConnectionSettings(config) { MqttCredentials(token = "two") }
            runCurrent()
            assertTrue(sessions.first().closed)
            assertEquals(listOf("one", "two"), sessions.map { it.token })
            settings.value = MqttConnectionSettings(config.copy(enabled = false)) { error("disabled") }
            runCurrent()
            assertTrue(sessions.last().closed)
            assertEquals(MqttStatus.DISABLED, states.last())
            job.cancelAndJoin()
        }

    @Test fun reconnectsAfterLossAndCancelsRetryOnDisable() =
        runTest {
            val job = launch { manager.run() }
            runCurrent()
            sessions.single().drop()
            runCurrent()
            assertEquals(MqttStatus.ERROR, states.last())
            advanceTimeBy(5001)
            assertEquals(2, sessions.size)
            assertTrue(MqttStatus.RECONNECTING in states)
            sessions.last().drop()
            runCurrent()
            settings.value = MqttConnectionSettings(config.copy(enabled = false)) { error("disabled") }
            advanceTimeBy(10000)
            assertEquals(2, sessions.size)
            job.cancelAndJoin()
        }

    @Test fun probeRequestsFreshIdAndClosesWithoutPublishing() =
        runTest {
            val session = Session {}
            val probe =
                MqttConnectionProbe {
                    assertTrue(it.clientId.isBlank())
                    session
                }
            assertTrue(probe.test(config, MqttCredentials(token = "dummy")))
            assertTrue(session.closed)
        }

    @Test fun probeTimesOutAndCloses() =
        runTest {
            val session = Session {}.apply { stall = true }
            assertEquals(false, MqttConnectionProbe { session }.test(config, MqttCredentials()))
            assertTrue(session.closed)
        }

    private class Session(
        private val lost: (MqttSession) -> Unit,
    ) : MqttSession {
        var closed = false
        var stall = false
        var token = ""

        override suspend fun connect(credentials: MqttCredentials) {
            if (stall) awaitCancellation()
            token = credentials.token
        }

        override suspend fun publish(payload: ByteArray) = error("No publish expected")

        override fun close() {
            closed = true
        }

        fun drop() = lost(this)
    }
}
