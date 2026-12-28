package com.sakinijino.booth

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler

/** One default-route listener per running capture. Registration and callbacks run on main. */
internal class TranslationNetwork(context: Context, private val main: Handler) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var observer: ConnectivityManager.NetworkCallback? = null

    fun watch(stream: AstClient) {
        stop()
        val cm = manager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var route: Network? = null
            private var usable: Boolean? = null
            private var validated = false

            fun update(network: Network?, caps: NetworkCapabilities?) {
                if (observer !== this) return
                // A route can reach the translation service even when Android's own
                // validation endpoint is blocked. Treat validation as a wake-up hint.
                val online = network != null && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
                val verified = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                val changed = route != null && network != null && route != network
                if (route != network || online != usable || verified && !validated) {
                    stream.networkChanged(online, changed)
                }
                route = network
                usable = online
                validated = verified
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update(network, caps)
            override fun onLost(network: Network) {
                if (network == route) update(null, null)
            }
        }
        try {
            observer = callback
            cm.registerDefaultNetworkCallback(callback, main)
            // Seed after registering. The callbacks supply their own ordered snapshots.
            val initial = cm.activeNetwork
            callback.update(initial, initial?.let(cm::getNetworkCapabilities))
        } catch (_: RuntimeException) {
            // Socket failures still drive bounded backoff if an OEM blocks observation.
            stop()
        }
    }

    fun stop() {
        val callback = observer ?: return
        observer = null
        runCatching { manager?.unregisterNetworkCallback(callback) }
    }
}
