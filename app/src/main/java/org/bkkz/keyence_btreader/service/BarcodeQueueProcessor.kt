package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.bkkz.keyence_btreader.data.local.BarcodeLogRecord
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import org.bkkz.keyence_btreader.data.transport.TransportType
import org.bkkz.keyence_btreader.data.transport.ble.GatewayStatus

/** The route can change while the BLE notification collector stays alive. All deadlines are epoch millis. */
class BarcodeQueueProcessor(
    private val repository: BarcodeRepository,
    private val onSendFailed: (TransportType, String) -> Unit,
    private val onError: (Exception) -> Unit,
    private val onDeliveryFailed: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun observeEvents(transport: BarcodeTransport) {
        transport.events.collect { event ->
            try {
                when (event) {
                    is TransportEvent.Acknowledged -> repository.acknowledge(event.recordId)
                    is TransportEvent.Failed -> {
                        val row = event.recordId?.let { repository.getPendingRecord(it) }
                        if (row != null &&
                            row.deliveryTransport == "BLE" &&
                            row.deliveryState in setOf("IN_FLIGHT", "AWAITING_ACK")
                        ) {
                            retry(row, event.reason)
                        }
                        onDeliveryFailed(event.reason)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onError(error)
            }
        }
    }

    // GW:0 pauses writes only. GW:1 resumes them. Older firmware may never report gateway status.
    suspend fun runBle(
        transport: BarcodeTransport,
        gateway: Flow<GatewayStatus>,
    ) {
        gateway
            .map { it != GatewayStatus.OFFLINE }
            .distinctUntilChanged()
            .collectLatest { ready -> if (ready) run(transport) }
    }

    suspend fun run(transport: BarcodeTransport) {
        transport.state
            .map { it is TransportState.Connected }
            .distinctUntilChanged()
            .collectLatest { connected ->
                if (connected) drain(transport)
            }
    }

    private suspend fun drain(transport: BarcodeTransport) {
        val ble = transport.type == TransportType.BLE
        while (currentCoroutineContext().isActive && transport.state.value is TransportState.Connected) {
            try {
                val row = repository.claimNext(transport.type, transport.readerId, now(), transport.sendTimeoutMs + HOLD_MS)
                if (row == null) {
                    awaitWork(ble)
                    continue
                }
                // A delayed ACK may have completed the record during the claim transaction.
                if (repository.getPendingRecord(row.id)?.lastAttemptAt != row.lastAttemptAt) continue
                send(transport, row)
                if (ble) delay(3_000L)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onError(error)
                delay(1_000L)
            }
        }
    }

    // Wait for a Room invalidation or the earliest deadline. New scans can preempt a long retry.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitWork(ble: Boolean) {
        repository
            .observeNextAttempt(ble)
            .distinctUntilChanged()
            .mapLatest { due ->
                if (due != null) delay(due - now())
                due != null
            }.first { it }
    }

    private suspend fun send(
        transport: BarcodeTransport,
        row: BarcodeLogRecord,
    ) {
        val result =
            try {
                currentCoroutineContext().ensureActive()
                transport.send(row)
            } catch (error: Exception) {
                withContext(NonCancellable) { uncertain(row) }
                throw error
            }
        // Persist a completed publish even if a network callback cancels this sender.
        withContext(NonCancellable) {
            when (result) {
                SendResult.Confirmed -> repository.acknowledge(row.id)
                SendResult.SentUnconfirmed -> repository.sentUnconfirmed(row.id)
                SendResult.AwaitingAck -> {
                    val deadline = now() + HOLD_MS
                    repository.reschedule(row, "AWAITING_ACK", deadline + backoff(row), deadline, null)
                }
                SendResult.Unknown -> uncertain(row)
                SendResult.Unavailable -> retry(row, "Transport unavailable")
                is SendResult.Failed -> {
                    retry(row, result.reason)
                    onSendFailed(transport.type, result.reason)
                }
            }
        }
    }

    private suspend fun uncertain(row: BarcodeLogRecord) {
        val deadline = now() + maxOf(HOLD_MS, backoff(row))
        repository.reschedule(row, "UNKNOWN", deadline, deadline, "Delivery uncertain")
    }

    private suspend fun retry(
        row: BarcodeLogRecord,
        reason: String,
    ) {
        repository.reschedule(row, "READY", now() + backoff(row), null, reason)
    }

    private fun backoff(row: BarcodeLogRecord): Long = (3_000L shl row.retryCount.coerceIn(0, 7)).coerceAtMost(300_000L)

    private companion object {
        const val HOLD_MS = 30_000L
    }
}
