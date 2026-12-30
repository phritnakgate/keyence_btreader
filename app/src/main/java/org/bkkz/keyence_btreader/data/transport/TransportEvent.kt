package org.bkkz.keyence_btreader.data.transport

sealed interface TransportEvent {
    data class Acknowledged(
        val recordId: Int,
    ) : TransportEvent

    data class Failed(
        val recordId: Int?,
        val reason: String,
    ) : TransportEvent
}
