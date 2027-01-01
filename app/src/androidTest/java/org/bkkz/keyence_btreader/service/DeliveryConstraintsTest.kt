package org.bkkz.keyence_btreader.service

import android.net.NetworkCapabilities
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryConstraintsTest {
    @Test
    fun recoveryAllowsCellularVpnAndPrivateNetworks() {
        val request = requireNotNull(DeliveryRecoveryWorker.constraints().requiredNetworkRequest)
        assertTrue(request.transportTypes.isEmpty())
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertFalse(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }
}
