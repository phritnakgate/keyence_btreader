package org.bkkz.keyence_btreader.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Workers request time on the same sender as the UI and scanner. They never open a transport. */
internal class DeliveryCoordinator(
    pendingCount: Flow<Int>,
    mqttEnabled: Flow<Boolean>,
) {
    private val workers = MutableStateFlow(0)
    private val pending = pendingCount.map { it > 0 }.distinctUntilChanged()
    val needsRecovery = combine(pending, mqttEnabled) { queued, enabled -> queued && enabled }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(
        visible: Flow<Boolean>,
        scannerConnected: Flow<Boolean>,
        deliver: suspend () -> Unit,
    ) {
        // Only foreground exit gets a grace period. Worker cancellation must release its own demand immediately.
        val foreground =
            visible
                .distinctUntilChanged()
                .mapLatest { active ->
                    if (!active) delay(5_000L)
                    active
                }.onStart { emit(false) }
        combine(foreground, scannerConnected, pending, workers) { shown, ble, queued, running ->
            shown || running > 0 || (queued && ble)
        }.distinctUntilChanged()
            .collectLatest { active -> if (active) deliver() }
    }

    suspend fun recover(): Boolean {
        if (!needsRecovery.first()) return true
        workers.update { it + 1 }
        try {
            return withTimeoutOrNull(90_000L) {
                needsRecovery.first { !it }
                true
            } ?: false
        } finally {
            workers.update { it - 1 }
        }
    }
}
