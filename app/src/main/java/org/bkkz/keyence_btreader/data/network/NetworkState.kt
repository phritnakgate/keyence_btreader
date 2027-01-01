package org.bkkz.keyence_btreader.data.network

/** Default route availability only. Broker connectivity is tracked by the transport. */
sealed interface NetworkState {
    data object Unavailable : NetworkState

    data class Available(
        val networkHandle: Long,
    ) : NetworkState
}

/** Android delivers callbacks for a registration serially. Keep one tracker per registration. */
internal class DefaultNetworkTracker {
    var state: NetworkState = NetworkState.Unavailable
        private set

    fun onAvailable(handle: Long) {
        state = NetworkState.Available(handle)
    }

    fun onLost(handle: Long) {
        if (state == NetworkState.Available(handle)) state = NetworkState.Unavailable
    }
}
