package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** One sender at a time, owned by the connection manager. BLE notifications outlive route changes. */
class BarcodeQueueProcessor(
    private val repository: BarcodeRepository,
    private val onSendFailed: (TransportType, String) -> Unit,
    private val onError: (Exception) -> Unit,
    private val onDeliveryFailed: (String) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    // Main-thread confined. This is a temporary retry guard, not a persistent delivery ledger.
    private val uncertain = mutableMapOf<Int, Long>()
    private val awaitingBle = mutableMapOf<Int, Long>()

    suspend fun observeEvents(transport: BarcodeTransport) {
        transport.events.collect { event ->
            when (event) {
                is TransportEvent.Acknowledged -> {
                    recover {
                        repository.acknowledge(event.recordId)
                        awaitingBle.remove(event.recordId)
                        uncertain.remove(event.recordId)
                    }
                }

                is TransportEvent.Failed -> {
                    event.recordId?.let { awaitingBle.remove(it) }
                    onDeliveryFailed(event.reason)
                }
            }
        }
    }

    suspend fun run(transport: BarcodeTransport) {
        while (currentCoroutineContext().isActive) {
            if (transport.state.value is TransportState.Connected) recover { sendBatch(transport) }
            delay(1000.milliseconds)
        }
    }

    private suspend fun sendBatch(transport: BarcodeTransport) {
        val mqtt = transport.type == TransportType.MQTT
        val time = now()
        awaitingBle.values.removeAll { it <= time }
        for (item in repository.getPendingRecords()) {
            if (transport.state.value !is TransportState.Connected) break
            val retryAt = uncertain[item.id]
            if (retryAt != null && (retryAt > now() || !transport.supportsConfirmation)) continue
            if (mqtt && item.id in awaitingBle) continue
            val record = repository.prepareAttempt(item.id, transport.type, transport.readerId) ?: continue
            currentCoroutineContext().ensureActive()
            if (transport.state.value !is TransportState.Connected) break
            // Cancellation during publish can race with PUBACK. Do not immediately resend via BLE.
            val result =
                try {
                    transport.send(record)
                } catch (error: Exception) {
                    if (mqtt) uncertain[record.id] = now() + HOLD_MS
                    throw error
                }
            when (result) {
                SendResult.AwaitingAck -> {
                    uncertain.remove(record.id)
                    awaitingBle[record.id] = now() + HOLD_MS
                    repository.markAsSent(record.id)
                }

                SendResult.Confirmed -> {
                    if (mqtt) uncertain[record.id] = now() + HOLD_MS
                    withContext(NonCancellable) { repository.acknowledge(record.id) }
                    uncertain.remove(record.id)
                }

                is SendResult.Failed -> {
                    onSendFailed(transport.type, result.reason)
                }

                SendResult.Unavailable -> {
                    Unit
                }

                SendResult.Unknown -> {
                    if (mqtt) {
                        uncertain[record.id] = now() + HOLD_MS
                    }
                }
            }
            delay(3.seconds)
        }
    }

    private suspend fun recover(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onError(error)
        }
    }

    private companion object {
        const val HOLD_MS = 30_000L
    }
}
