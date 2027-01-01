package org.bkkz.keyence_btreader.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

class NetworkMonitor(
    context: Context,
) {
    private val connectivityManager =
        checkNotNull(context.applicationContext.getSystemService(ConnectivityManager::class.java))

    /** Collect once per active session. A private broker may be reachable without public internet. */
    val state: Flow<NetworkState> =
        callbackFlow<NetworkState> {
            val tracker = DefaultNetworkTracker()
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        tracker.onAvailable(network.networkHandle)
                        trySend(tracker.state)
                    }

                    override fun onLost(network: Network) {
                        tracker.onLost(network.networkHandle)
                        trySend(tracker.state)
                    }
                }

            // No callback is guaranteed at startup when there is no default network.
            trySend(tracker.state)
            connectivityManager.registerDefaultNetworkCallback(callback)
            awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
        }.conflate().distinctUntilChanged()
}
