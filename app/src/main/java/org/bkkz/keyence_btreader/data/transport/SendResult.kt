package org.bkkz.keyence_btreader.data.transport

sealed interface SendResult {
    /** Delivery has already been acknowledged by the destination. */
    data object Confirmed : SendResult

    /** QoS 0 completed locally. No broker receipt exists. */
    data object SentUnconfirmed : SendResult

    /** The transport accepted the send. Watch BarcodeTransport.events for the outcome. */
    data object AwaitingAck : SendResult

    /** The transport was not ready and no send was attempted. */
    data object Unavailable : SendResult

    /** Delivery is uncertain. Immediate failover could duplicate the record. */
    data object Unknown : SendResult

    /** The attempt failed with known non-delivery. */
    data class Failed(
        val reason: String,
    ) : SendResult
}
