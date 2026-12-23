package com.rmusic.player.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's connection, followed once for the whole app.
 *
 * Android announces a network before it really works: the address, the DNS servers and the check
 * that it reaches the internet arrive up to several seconds later, and an app in the background can
 * have its network blocked until it is opened. One attempt right after "available" is therefore not
 * enough. [restored] changes at each of those moments, and whatever failed for lack of connection
 * (Home, a search, the song, its lyrics, covers) tries again every time it changes.
 */
internal object NetworkMonitor {
    private const val TAG = "RMusicRed"

    private val _restored = MutableStateFlow(0)
    /** Counts the times the connection came back. Its value means nothing; only that it changed. */
    val restored = _restored.asStateFlow()

    @Volatile private var started = false
    @Volatile private var network: Network? = null
    @Volatile private var validated = false
    @Volatile private var blocked = false

    /** The phone has no network at all, so a request cannot succeed. False when it is not known. */
    val offline: Boolean get() = started && network == null

    /**
     * There is a network and Android confirmed that it reaches the internet. Only for choosing what
     * to tell the user and when to retry: a few networks work without that confirmation, so requests
     * are never held back because of this.
     */
    val connected: Boolean get() = !started || network != null && validated && !blocked

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) =
            update(network, validated = this@NetworkMonitor.network == network && validated, blocked = false)
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            update(network, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), blocked)
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = update(network, validated, blocked)
        override fun onLost(network: Network) = update(null, validated = false, blocked = false)
    }

    @Synchronized fun start(context: Context) {
        if (started) return
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            // No callback arrives when the app starts without a network: the first state is read here.
            network = manager.activeNetwork
            validated = manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            manager.registerDefaultNetworkCallback(callback)
            started = true
        }.onFailure { Log.w(TAG, "No se puede vigilar la conexión: ${it.message}") }
    }

    /** The app came to the foreground: what failed in the background is tried again. */
    fun recheck() { if (!offline) signal() }

    @Synchronized private fun update(network: Network?, validated: Boolean, blocked: Boolean) {
        val wasConnected = connected
        val arrived = network != null && network != this.network
        this.network = network
        this.validated = validated
        this.blocked = blocked
        if (arrived || connected && !wasConnected) signal()
    }

    @Synchronized private fun signal() { _restored.value++ }
}
