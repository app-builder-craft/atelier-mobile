package atelier.mobile.android

import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal fun ConnectivityManager.reseauxSession() = callbackFlow<Network?> {
    val suivi = object : ConnectivityManager.NetworkCallback() {
        private var courant: Network? = null
        override fun onAvailable(network: Network) {
            courant = network
            trySend(network)
        }

        override fun onLost(network: Network) {
            if (courant == network) {
                courant = null
                trySend(null)
            }
        }
    }
    trySend(null)
    registerDefaultNetworkCallback(suivi)
    awaitClose { unregisterNetworkCallback(suivi) }
}.conflate().distinctUntilChanged().map { it != null }
