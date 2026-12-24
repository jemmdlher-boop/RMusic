package com.rmusic.player.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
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
 *
 * Android's word is not enough either. When the Wi-Fi stays on and it is the router that loses the
 * internet, Android checks again less and less often, up to every 10 minutes, so after a long outage
 * it takes that long to notice that the internet is back; and it may never notice a short one. So
 * once a request gets no answer, the app asks by itself every few seconds until a server answers.
 */
internal object NetworkMonitor {
    private const val TAG = "RMusicRed"
    /** Small answers from the two servers the app needs anyway; some networks block one of them. */
    private val PROBE_URLS = arrayOf("https://www.youtube.com/generate_204", "https://open.spotify.com/robots.txt")
    /** Short for each address of a server, so that one that hangs (often IPv6) leaves time for the next. */
    private const val PROBE_CONNECT_MS = 3_000
    private const val PROBE_READ_MS = 5_000
    private const val PROBE_LIMIT_MS = 12_000L
    /** Waits between checks while nothing answers, with the app on screen. */
    private val PROBE_DELAYS_MS = longArrayOf(2_000L, 3_000L, 5_000L, 5_000L, 10_000L)
    private const val BACKGROUND_PROBE_DELAY_MS = 30_000L
    /**
     * When only one server is down, the network answers at the first check and what failed is tried
     * again. These waits keep that from repeating all the time while the server stays down.
     */
    private val FALSE_ALARM_DELAYS_MS = longArrayOf(0L, 30_000L, 120_000L, 600_000L)
    private const val FALSE_ALARM_MEMORY_MS = 15L * 60L * 1000L

    private val _restored = MutableStateFlow(0)
    /** Counts the times the connection came back. Its value means nothing; only that it changed. */
    val restored = _restored.asStateFlow()

    /**
     * Changes when the phone gets another network, loses it, or the one it has starts to work. A
     * request sent before that may hang until its timeout: EngineHttp drops it and sends it again.
     */
    @Volatile var generation = 0
        private set

    private var manager: ConnectivityManager? = null
    @Volatile private var started = false
    @Volatile private var network: Network? = null
    /** Android's opinion: the network reaches the internet. */
    @Volatile private var validated = false
    @Volatile private var blocked = false
    /** The app's own experience with this network, which counts more; null while there is none. */
    @Volatile private var answers: Boolean? = null

    private val probes = Executors.newScheduledThreadPool(1) { task -> Thread(task, "RMusicRed").apply { isDaemon = true } }
    private val senders = Executors.newCachedThreadPool { task -> Thread(task, "RMusicRed").apply { isDaemon = true } }
    private var nextProbe: ScheduledFuture<*>? = null
    private var failedProbes = 0
    /** The checks started because a request failed, not because the network is new. */
    private var suspected = false
    private var falseAlarms = 0
    private var lastFalseAlarm = 0L
    @Volatile private var onScreen = false

    /** Asks a server if it is there. Replaced in tests. */
    internal var probe: () -> Boolean = ::serverAnswers

    /** The phone has no network at all, so a request cannot succeed. False when it is not known. */
    val offline: Boolean get() = started && network == null

    /**
     * There is a network and it reaches the internet, as far as it is known. Only for choosing what
     * to tell the user and when to retry: requests are never held back because of this.
     */
    val connected: Boolean get() = !started || network != null && !blocked && (answers ?: validated)

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) =
            update(network, validated = this@NetworkMonitor.network == network && validated, blocked = false)
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            update(network, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), blocked)
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = update(network, validated, blocked)
        override fun onLost(network: Network) {
            // The loss of a network that has already been replaced does not leave the phone without one.
            if (this@NetworkMonitor.network.let { it == null || it == network }) update(null, validated = false, blocked = false)
        }
    }

    @Synchronized fun start(context: Context) {
        if (started) return
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            // No callback arrives when the app starts without a network: the first state is read here.
            network = manager.activeNetwork
            validated = manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            manager.registerDefaultNetworkCallback(callback)
            this.manager = manager
            started = true
            checkSoon()
        }.onFailure { Log.w(TAG, "No se puede vigilar la conexión: ${it.message}") }
    }

    /**
     * The app came to the foreground: what failed in the background is tried again. The state is read
     * again too, because an app that slept for hours may not have received every notice.
     */
    fun recheck() {
        onScreen = true // Also when the activity gets here before start().
        val manager = manager ?: return
        val before = _restored.value
        runCatching {
            val active = manager.activeNetwork
            val works = manager.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            // No network can also mean one that is still blocked for this app; its callback says so.
            if (active != null) update(active, works, blocked = false)
        }
        synchronized(this) {
            failedProbes = 0
            falseAlarms = 0
            checkSoon(0L)
        }
        if (!offline && _restored.value == before) signal()
    }

    /** The app left the screen: with no internet it asks less often, to save battery. */
    fun background() { onScreen = false }

    /** A server answered a request, whatever it said: this network works, even if Android does not know it yet. */
    fun answered() {
        if (!started || answers == true || answers == null && validated) return
        works(network ?: return)
    }

    /** Nobody answered a request that was tried enough, although there is a network. */
    @Synchronized fun unanswered() {
        if (!started || network == null || answers == false) return
        if (connected) { suspected = true; failedProbes = 0 }
        answers = false
        if (nextProbe == null) checkSoon()
    }

    @Synchronized private fun update(network: Network?, validated: Boolean, blocked: Boolean) {
        val wasConnected = connected
        val arrived = network != null && network != this.network
        val lost = network == null && this.network != null
        // What the app knew was about another network, or older than what Android has just found out.
        if (arrived || lost || validated != this.validated) answers = null
        if (arrived || lost) { failedProbes = 0; falseAlarms = 0; suspected = false }
        this.network = network
        this.validated = validated
        this.blocked = blocked
        val works = connected && !wasConnected
        if (arrived || lost || works) generation++
        if (arrived || works) signal()
        if (connected || network == null) { nextProbe?.cancel(false); nextProbe = null }
        else if (nextProbe == null) checkSoon()
    }

    @Synchronized private fun works(target: Network) {
        if (target != network) return
        val wasConnected = connected
        answers = true
        nextProbe?.cancel(false); nextProbe = null
        if (!wasConnected && connected) {
            Log.i(TAG, "La red responde")
            generation++
            // Answering at the first question means that what failed was one server, not the network.
            if (suspected && failedProbes == 0) signalAfterFalseAlarm() else { falseAlarms = 0; signal() }
            suspected = false
            failedProbes = 0
        }
        // Android checks the network now instead of minutes later: downloads wait for its word.
        if (!validated) runCatching { manager?.reportNetworkConnectivity(target, true) }
    }

    @Synchronized private fun checkSoon(delay: Long = PROBE_DELAYS_MS[0]) {
        if (connected || network == null) return
        nextProbe?.cancel(false)
        nextProbe = probes.schedule({ check() }, delay, TimeUnit.MILLISECONDS)
    }

    @Synchronized private fun signalAfterFalseAlarm() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastFalseAlarm > FALSE_ALARM_MEMORY_MS) falseAlarms = 0
        lastFalseAlarm = now
        val wait = FALSE_ALARM_DELAYS_MS[falseAlarms.coerceAtMost(FALSE_ALARM_DELAYS_MS.lastIndex)]
        falseAlarms++
        if (wait == 0L) signal() else probes.schedule({ signal() }, wait, TimeUnit.MILLISECONDS)
    }

    private fun check() {
        val target = synchronized(this) {
            nextProbe = null
            network.takeIf { !connected && !blocked }
        } ?: return
        // Looking up a name can take half a minute and cannot be interrupted, so it is left behind.
        val sent = senders.submit<Boolean> { runCatching(probe).getOrDefault(false) }
        val answered = runCatching { sent.get(PROBE_LIMIT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!sent.isDone) sent.cancel(true)
        synchronized(this) {
            if (target != network || connected || nextProbe != null) return
            if (answered) works(target) else {
                answers = false
                failedProbes++
                checkSoon(if (onScreen) PROBE_DELAYS_MS[failedProbes.coerceAtMost(PROBE_DELAYS_MS.lastIndex)] else BACKGROUND_PROBE_DELAY_MS)
            }
        }
    }

    private fun serverAnswers(): Boolean = PROBE_URLS.any { url -> runCatching { serverAnswers(url) }.getOrDefault(false) }

    private fun serverAnswers(url: String): Boolean {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = PROBE_CONNECT_MS
            connection.readTimeout = PROBE_READ_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", EngineHttp.BROWSER_UA)
            connection.responseCode > 0
        } finally { connection.disconnect() }
    }

    @Synchronized private fun signal() { _restored.value++ }
}
