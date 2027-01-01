package org.bkkz.keyence_btreader.service

import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import org.bkkz.keyence_btreader.ReaderApplication
import java.util.concurrent.TimeUnit

class DeliveryRecoveryWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val app = applicationContext as ReaderApplication
            if (app.delivery.recover()) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("Delivery", "Recovery deferred", error)
            Result.retry()
        }

    companion object {
        private const val NAME = "barcode-delivery-recovery"

        internal fun constraints(): Constraints {
            // A private LAN or VPN may have no validated Internet. MQTT still uses the default route.
            val network = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
            return Constraints.Builder().setRequiredNetworkRequest(network, NetworkType.CONNECTED).build()
        }

        internal suspend fun schedule(
            context: Context,
            needsRecovery: Flow<Boolean>,
        ) {
            val manager = WorkManager.getInstance(context)
            val constraints = constraints()
            needsRecovery.collectLatest { needed ->
                if (!needed) return@collectLatest
                // Observe completion too: a scan can arrive just as the previous worker returns success.
                manager
                    .getWorkInfosForUniqueWorkFlow(NAME)
                    .onEach { jobs ->
                        if (jobs.none { !it.state.isFinished }) {
                            val request =
                                OneTimeWorkRequestBuilder<DeliveryRecoveryWorker>()
                                    .setConstraints(constraints)
                                    .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                                    .build()
                            manager.enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request).await()
                        }
                    }.retryWhen { error, _ ->
                        Log.w("Delivery", "Cannot schedule delivery", error)
                        delay(5_000L)
                        true
                    }.collect {}
            }
        }
    }
}
