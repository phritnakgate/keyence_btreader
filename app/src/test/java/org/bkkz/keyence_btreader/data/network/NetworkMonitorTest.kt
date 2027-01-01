package org.bkkz.keyence_btreader.data.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkMonitorTest {
    private val tracker = DefaultNetworkTracker()

    @Test
    fun startsUnavailableUntilDefaultNetworkArrives() {
        assertEquals(NetworkState.Unavailable, tracker.state)
        tracker.onAvailable(1L)
        assertEquals(NetworkState.Available(1L), tracker.state)
    }

    @Test
    fun losingCurrentNetworkMakesRouteUnavailable() {
        tracker.onAvailable(1L)
        tracker.onLost(1L)
        assertEquals(NetworkState.Unavailable, tracker.state)
    }

    @Test
    fun replacementNetworkIsVisibleWithoutAnOfflineGap() {
        tracker.onAvailable(1L)
        tracker.onAvailable(2L)
        assertEquals(NetworkState.Available(2L), tracker.state)
    }

    @Test
    fun losingPreviousNetworkDoesNotClearReplacement() {
        tracker.onAvailable(1L)
        tracker.onAvailable(2L)
        tracker.onLost(1L)
        assertEquals(NetworkState.Available(2L), tracker.state)
    }
}
