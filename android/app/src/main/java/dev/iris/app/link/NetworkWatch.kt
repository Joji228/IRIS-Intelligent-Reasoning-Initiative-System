package dev.iris.app.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/**
 * Calls [onMoved] when the phone goes to another network (Wi-Fi to mobile data, or back after none):
 * a connection made over the old one is probably dead, though nothing says so. Returns how to stop.
 */
fun watchNetwork(context: Context, onMoved: () -> Unit): () -> Unit {
    val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return {}
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var last: Network? = null
        private var first = true

        override fun onAvailable(network: Network) {
            // (The one in use right now is reported too, as soon as this starts.)
            if (!first && network != last) onMoved()
            first = false
            last = network
        }

        override fun onLost(network: Network) {
            // Back on the same one later is a new start as well.
            if (network == last) last = null
            first = false
        }
    }
    // (Refused only when an app has far too many of these: then the pings notice, a little later.)
    return if (runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess) {
        { runCatching { cm.unregisterNetworkCallback(callback) } }
    } else {
        {}
    }
}
