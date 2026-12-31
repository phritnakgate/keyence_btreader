package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bkkz.keyence_btreader.data.repository.BarcodeRepository
import org.bkkz.keyence_btreader.data.transport.BarcodeTransport
import org.bkkz.keyence_btreader.data.transport.SendResult
import org.bkkz.keyence_btreader.data.transport.TransportEvent
import org.bkkz.keyence_btreader.data.transport.TransportState
import kotlin.time.Duration.Companion.milliseconds

/** One worker per transport session. The caller owns the session and cancels both loops. */
class BarcodeQueueProcessor(
    private val repository: BarcodeRepository,
    private val transport: BarcodeTransport,
    private val onSendFailed: (String) -> Unit,
    private val onError: (Exception) -> Unit,
    private val onDeliveryFailed: (String) -> Unit = onSendFailed,
) {
    suspend fun run() =
        coroutineScope {
            // Subscribe before sending so even an immediate ACK has a receiver.
            launch(start = CoroutineStart.UNDISPATCHED) {
                transport.events.collect { event ->
                    when (event) {
                        is TransportEvent.Acknowledged -> {
                            recover {
                                repository.acknowledge(event.recordId)
                            }
                        }

                        is TransportEvent.Failed -> {
                            onDeliveryFailed(event.reason)
                        }
                    }
                }
            }

            while (isActive) {
                if (connected()) recover { sendBatch() }
                delay(POLL_INTERVAL_MS.milliseconds)
            }
        }

    private fun connected() = transport.state.value is TransportState.Connected

    private suspend fun sendBatch() {
        for (item in repository.getPendingRecords()) {
            if (!connected()) break
            // The batch snapshot may predate an ACK received during the previous delay.
            val record = repository.getPendingRecord(item.id) ?: continue
            currentCoroutineContext().ensureActive()
            if (!connected()) break
            when (val result = transport.send(record.id, record.barcode)) {
                SendResult.AwaitingAck -> repository.markAsSent(record.id)
                SendResult.Confirmed -> repository.acknowledge(record.id)
                is SendResult.Failed -> onSendFailed(result.reason)
                SendResult.Unavailable, SendResult.Unknown -> Unit
            }
            delay(SEND_INTERVAL_MS.milliseconds)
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
        const val POLL_INTERVAL_MS = 1000L
        const val SEND_INTERVAL_MS = 3000L
    }
}
