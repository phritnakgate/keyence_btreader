package org.bkkz.keyence_btreader.data.transport

sealed interface TransportState {
    data object Disconnected : TransportState

    data object Connecting : TransportState

    data class Connected(
        val deviceName: String,
    ) : TransportState

    data class Error(
        val message: String,
    ) : TransportState
}
