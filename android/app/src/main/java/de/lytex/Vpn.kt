package de.lytex

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.amnezia.awg.backend.BackendException
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The phone's own WireGuard connection home: this app is its VPN client. */
object Vpn {
    enum class Problem { NOT_PAIRED, AWAY, NOT_READY, REFUSED, NO_INTERNET, FAILED }
    class Failed(val problem: Problem) : Exception(problem.name)
    class Status(val received: Long, val sent: Long, val handshake: Long)
    class Access(val address: String, val server: String)
    /** One way home. [disguise] makes it AmneziaWG: the same tunnel, its packets looking different. */
    class Way(val kind: String, val endpoint: String, val mtu: Int, val disguise: Map<String, Long> = emptyMap()) {
        val hidden: Boolean get() = disguise.isNotEmpty()
    }

    /** One wish to be connected, from connecting to disconnecting. Its thread alone builds tunnels. */
    private class Run {
        @Volatile var on = true
        private val bell = Semaphore(0)
        fun ring() = bell.release()

        /** True when something happened that is worth a look before the time is up. */
        fun pause(time: Long): Boolean = bell.tryAcquire(time, TimeUnit.MILLISECONDS).also { bell.drainPermits() }
    }

    @Volatile private var run: Run? = null
    /** Since when home does not answer; 0 while it does. */
    @Volatile var searchingSince = 0L
        private set
    @Volatile var trouble: Problem? = null
        private set
    @Volatile var way: Way? = null
        private set
    /** From the last key exchange. Sealed in the store too: until the Pi falls back, only this key opens the tunnel. */
    @Volatile private var pqKey: String? = null
    private var pqSeen = 0L
    private var pqTried = 0L
    @Volatile private var current: String? = null
    @Volatile private var lastKeyUsed = false
    private val known = mutableMapOf<String, String>()
    private var listening = false
    @Volatile private var backend: GoBackend? = null
    private val tunnel = object : Tunnel {
        override fun getName() = "piguard"
        override fun onStateChange(newState: Tunnel.State) = Unit
    }

    private fun backend(context: Context) = backend ?: GoBackend(context.applicationContext).also { backend = it }

    val running: Boolean get() = backend?.getState(tunnel) == Tunnel.State.UP
    /** The person wants the VPN, whether home answers right now or not. */
    val active: Boolean get() = run?.on == true
    val connected: Boolean get() = active && running && searchingSince == 0L
    val quantum: Boolean get() = connected && pqKey != null

    /** Asks for the VPN; from then on a thread of its own connects and stays at it until [down]. Call off the main thread. */
    fun up(context: Context, store: Store) {
        if (store.vpnConfig == null) fetch(store)
        synchronized(this) {
            if (active) return
            if (VpnService.prepare(context) != null) throw Failed(Problem.REFUSED)
            store.vpnWanted = true
            store.vpnHeld = false
            trouble = null
            searchingSince = System.currentTimeMillis()
            pqTried = 0L
            loadKey(store)
            listen(context.applicationContext)
            val mine = Run().also { run = it }
            thread(isDaemon = true, name = "vpn") { keep(context.applicationContext, store, mine) }
        }
    }

    /** Connects, watches and connects again. Errors only cost time here: giving up would leave the phone offline. */
    private fun keep(context: Context, store: Store, run: Run) {
        while (run.on) {
            try {
                search(context, store, run)
                hold(context, store, run)
                if (run.on) searchingSince = System.currentTimeMillis()
            } catch (e: Failed) {
                Log.w(TAG, "stopped: ${e.problem}")
                giveUp(context, store, run, e.problem)
            } catch (e: Exception) {
                Log.w(TAG, "trying again: ${e.javaClass.simpleName}")
                trouble = Problem.FAILED
                run.pause(RETRY)
            }
        }
    }

    /** Goes round the ways home until one answers. */
    private fun search(context: Context, store: Store, run: Run) {
        var ways = order(context, store)
        var plan = VpnPlan(ways.size)
        var before = status()
        current = null // a tunnel that went silent is built again, with a new socket
        while (run.on) {
            if (outside(context) == null) { // no way can work; the tunnel stays, so nothing leaves past it
                trouble = Problem.NO_INTERNET
                run.pause(OFFLINE_CHECK)
                if (running && probe(run)) return answered(store)
                continue
            }
            val step = plan.next(pqKey != null && VpnPlan.keyValid(pqSeen, System.currentTimeMillis()))
            if (connect(context, store, run, ways[step.way], step.lastKey)) before = null
            when (wait(run, plan.wait, before)) {
                Answer.YES -> return answered(store)
                Answer.NO -> Unit
                Answer.GONE -> {
                    run.pause(plan.wait / 6)
                    if (!running && otherActive(context)) throw Failed(Problem.REFUSED) // another VPN was chosen: do not fight it
                }
                Answer.CHANGED -> { // another network or the screen came on: all ways are worth a quick try again
                    ways = order(context, store)
                    plan = VpnPlan(ways.size)
                }
            }
        }
    }

    private enum class Answer { YES, NO, GONE, CHANGED }

    private fun answered(store: Store) {
        searchingSince = 0L
        trouble = null
        if (!lastKeyUsed) forgetKey(store) // the starting key works, so the Pi has given up the other one
        way?.takeIf { it.kind != LOCAL }?.let { store.vpnEndpoint = it.endpoint }
    }

    /** Points the tunnel at one way; true if it was built. One that already does this is left alone: WireGuard keeps asking. */
    private fun connect(context: Context, store: Store, run: Run, chosen: Way?, lastKey: Boolean): Boolean {
        val text = store.vpnConfig ?: throw Failed(Problem.NOT_PAIRED)
        val target = try {
            chosen?.let { resolve(context, it) }
        } catch (_: IOException) {
            trouble = Problem.NO_INTERNET
            return false
        }
        val wanted = prepared(text, chosen, target, if (lastKey) pqKey else null, store.vpnExcluded)
        synchronized(this) {
            if (!run.on || running && wanted == current) return false
            start(context, wanted, lastKey)
            way = chosen
        }
        return true
    }

    /** Android has one tunnel only: the old one ends just before the new one starts. */
    private fun start(context: Context, text: String, lastKey: Boolean) {
        current = null
        try {
            backend(context).setState(tunnel, Tunnel.State.UP, Config.parse(text.byteInputStream()))
        } catch (e: BackendException) {
            Log.w(TAG, "tunnel refused: ${e.reason}")
            if (e.reason == BackendException.Reason.VPN_NOT_AUTHORIZED) throw Failed(Problem.REFUSED)
            throw e
        }
        current = text
        lastKeyUsed = lastKey
        trouble = null
    }

    /** [before]: the numbers of a tunnel that was there already; a new one starts at zero. */
    private fun wait(run: Run, time: Long, before: Status?): Answer {
        val until = SystemClock.elapsedRealtime() + time
        while (run.on) {
            val now = status() ?: return Answer.GONE
            val greeted = now.handshake > (before?.handshake ?: 0)
            if (greeted || now.handshake > 0 && before != null && now.received > before.received) return Answer.YES
            if (SystemClock.elapsedRealtime() >= until) return Answer.NO
            if (run.pause(POLL)) return Answer.CHANGED
        }
        return Answer.NO
    }

    /** Connected: returns when home stopped answering, or the VPN is over. */
    private fun hold(context: Context, store: Store, run: Run) {
        var before = status() ?: return
        while (run.on) {
            if (pqKey == null && exchange(context, store, run)) {
                // The new key needs a new tunnel. If it stays silent, search() finds the key that works.
                var answer = wait(run, VpnPlan.WAY_WAIT, null)
                while (answer == Answer.CHANGED) answer = wait(run, VpnPlan.WAY_WAIT, null)
                if (answer != Answer.YES) return
                before = status() ?: return
            }
            keepKey(store, before.handshake)
            val nudged = run.pause(CHECK_EVERY)
            val now = status() ?: return
            keepKey(store, now.handshake)
            val old = System.currentTimeMillis() - now.handshake
            if (old >= VpnPlan.KEY_VALID && pqKey != null) return // slept: the Pi is back at the starting key
            val oneSided = now.received == before.received && now.sent - before.sent > VpnPlan.ONE_SIDED
            if ((nudged || oneSided || old >= VpnPlan.STALE) && run.on && !probe(run)) return
            before = status() ?: return
        }
    }

    /** Any answer from the Pi counts, also "nothing listens here", and WireGuard confirms what it receives. */
    private fun probe(run: Run): Boolean {
        val before = status()?.received ?: return false
        repeat(PROBES) {
            if (!run.on) return false
            val from = SystemClock.elapsedRealtime()
            runCatching { Socket().use { it.connect(InetSocketAddress(HOME, Net.PORT), PROBE_WAIT) } }
            if ((status()?.received ?: return false) > before) return true
            val rest = PROBE_WAIT - (SystemClock.elapsedRealtime() - from)
            if (rest > 0) Thread.sleep(rest) // refused at once, for example while the network changes
        }
        return (status()?.received ?: return false) > before
    }

    /** Fetches a post-quantum key through the tunnel, then connects with it. Android cannot swap it in a running tunnel. */
    private fun exchange(context: Context, store: Store, run: Run): Boolean {
        val time = SystemClock.elapsedRealtime()
        if (pqTried != 0L && time - pqTried < KEY_RETRY) return false
        pqTried = time
        val text = store.vpnConfig ?: return false
        val start = text.lines().firstOrNull { it.startsWith("PresharedKey") }?.substringAfter('=')?.trim() ?: return false
        val raw = runCatching { Base64.decode(start, Base64.NO_WRAP) }.getOrNull() ?: return false
        val key = Base64.encodeToString(Kem.newKey(raw) ?: return false, Base64.NO_WRAP)
        synchronized(this) {
            val now = current ?: return false
            if (!run.on || !running) return false
            pqKey = key
            pqSeen = System.currentTimeMillis()
            store.vpnKey = "$pqSeen $key"
            start(context, now.lines().joinToString("\n") { if (it.startsWith("PresharedKey")) "PresharedKey = $key" else it }, true)
        }
        return true
    }

    private fun keepKey(store: Store, greeted: Long) {
        val key = pqKey ?: return
        if (greeted <= pqSeen) return
        synchronized(this) {
            if (!active || pqKey != key) return
            pqSeen = greeted
            store.vpnKey = "$greeted $key"
        }
    }

    private fun loadKey(store: Store) {
        val (seen, key) = store.vpnKey?.split(' ')?.takeIf { it.size == 2 } ?: return forgetKey(store)
        pqSeen = seen.toLongOrNull() ?: 0L
        if (VpnPlan.keyValid(pqSeen, System.currentTimeMillis())) pqKey = key else forgetKey(store)
    }

    private fun forgetKey(store: Store) {
        if (pqKey == null && store.vpnKey == null) return
        pqKey = null
        store.vpnKey = null
    }

    /** Something changed on the phone that may have broken or repaired the connection. */
    private fun listen(context: Context) {
        if (listening) return
        listening = true
        context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(Net.REAL, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = nudge()
            override fun onLost(network: Network) = nudge()
        })
        // Asleep, the phone greets nobody and the Pi forgets its key. Look at once, not at the next check.
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = nudge()
        }, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    private fun nudge() {
        run?.ring()
    }

    /** The network under the VPN. */
    private fun outside(context: Context): Network? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return manager.allNetworks.mapNotNull { network -> manager.getNetworkCapabilities(network)?.let { network to it } }
            .filter { (_, can) -> can.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) }
            .maxByOrNull { (_, can) ->
                (if (can.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 2 else 0) + (if (can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 1 else 0)
            }?.first
    }

    /** The way that answered last, the others, and in a Wi-Fi the Pi's own address there. */
    private fun order(context: Context, store: Store): List<Way?> {
        val all = ways(store)
        val first = all.firstOrNull { it.endpoint == store.vpnEndpoint }
        val network = outside(context)
        val wifi = network != null && context.getSystemService(ConnectivityManager::class.java)
            .getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val port = all.firstOrNull { !it.hidden && it.kind != "relay" }?.endpoint?.substringAfterLast(':')
        val local = if (wifi) VpnPlan.localEndpoint(store.url, port)?.let { Way(LOCAL, it, 0) } else null
        return (listOfNotNull(first) + all.filter { it !== first } + listOfNotNull(local)).ifEmpty { listOf(null) }
    }

    /** Looked up outside the tunnel, so the old one can stay until the new one is ready to start. */
    private fun resolve(context: Context, way: Way): String {
        val host = way.endpoint.substringBeforeLast(':').trim('[', ']')
        val found = try {
            outside(context)?.getAllByName(host) ?: InetAddress.getAllByName(host)
        } catch (e: IOException) {
            return known[way.endpoint] ?: throw e
        }
        val six = found.firstOrNull { it is Inet6Address }
        val address = (if (way.kind == "ipv6") six else found.firstOrNull { it is Inet4Address } ?: six)
            ?: throw UnknownHostException(way.kind)
        val text = address.hostAddress!!.substringBefore('%')
        return "${if (address is Inet6Address) "[$text]" else text}:${way.endpoint.substringAfterLast(':')}".also { known[way.endpoint] = it }
    }

    /** The access with one way and key filled in. */
    private fun prepared(text: String, chosen: Way?, target: String?, key: String?, excluded: Set<String>): String {
        val extra = mutableListOf<String>()
        if (chosen != null && chosen.mtu != 0) extra += "MTU = ${chosen.mtu}"
        if (excluded.isNotEmpty()) extra += "ExcludedApplications = ${excluded.joinToString(", ")}"
        // Jc, S1, H1 and the rest; without them it is plain WireGuard.
        chosen?.disguise?.filterKeys { it in DISGUISE }?.forEach { (name, value) -> extra += "$name = $value" }
        return text.lines().filterNot { it.startsWith("MTU") && chosen != null }.flatMap {
            when {
                it.startsWith("PrivateKey") -> listOf(it) + extra
                it.startsWith("Endpoint") && target != null -> listOf("Endpoint = $target")
                it.startsWith("PresharedKey") && key != null -> listOf("PresharedKey = $key")
                else -> listOf(it)
            }
        }.joinToString("\n")
    }

    /** The normal ways first; the disguised ones only after them, as they cost a little more. */
    fun ways(store: Store): List<Way> = parse(store.vpnWays) + parse(store.vpnHidden)

    private fun parse(json: String?): List<Way> = runCatching {
        val list = JSONArray(json ?: "[]")
        (0 until list.length()).map { list.getJSONObject(it) }.map { item ->
            val disguise = item.optJSONObject("awg")?.let { awg -> awg.keys().asSequence().associateWith { awg.getLong(it) } }.orEmpty()
            Way(item.getString("kind"), item.getString("endpoint"), item.optInt("mtu"), disguise)
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun down(context: Context, store: Store) {
        store.vpnWanted = false
        stop(context)
    }

    private fun stop(context: Context) {
        run?.let {
            it.on = false
            it.ring()
        }
        run = null
        searchingSince = 0L
        trouble = null
        current = null
        if (running) runCatching { backend(context).setState(tunnel, Tunnel.State.DOWN, null) }
            .onFailure { Log.w(TAG, "not stopped cleanly: ${it.javaClass.simpleName}") }
    }

    /** Android took the VPN away or the login is gone: trying again would only fight the person's choice. */
    @Synchronized
    private fun giveUp(context: Context, store: Store, mine: Run, problem: Problem) {
        mine.on = false
        if (run !== mine) return
        down(context, store)
        trouble = problem
    }

    /** The person's own tap: automatic connecting waits until this phone was home again. */
    fun disconnect(context: Context, store: Store) {
        store.vpnHeld = true
        down(context, store)
    }

    /** After a restart of the phone or the app. Never asks anything, Android's consent must still stand. */
    fun resume(context: Context, store: Store) {
        if (store.vpnWanted && !active && !otherActive(context) && VpnService.prepare(context) == null) {
            runCatching { up(context, store) }.onFailure { Log.i(TAG, "not resumed: ${it.message}") }
        }
    }

    /** A new choice of apps takes effect by connecting again. */
    fun reconnect(context: Context, store: Store) {
        if (!active) return
        synchronized(this) { stop(context) }
        up(context, store)
    }

    /** When the network changes. Away from home means pi-guard cannot be reached directly. */
    fun autoConnect(context: Context, store: Store) {
        if (!store.vpnAuto || active || store.vpnConfig == null || otherActive(context)) return
        val home = store.url ?: return
        if (outside(context) == null) return // the next network asks again
        if (Net.isHome(store, home)) {
            store.vpnHeld = false
            return
        }
        if (store.vpnHeld || VpnService.prepare(context) != null) return
        runCatching { up(context, store) }.onFailure { Log.i(TAG, "not connected by itself: ${it.message}") }
    }

    /** Whenever pi-guard is in reach: creates the access, or picks up one renewed in the dashboard. */
    fun sync(store: Store) {
        runCatching { fetch(store) }.onFailure { Log.i(TAG, "no access yet: ${it.message}") }
        runCatching { learnAddresses(store) }
    }

    private fun learnAddresses(store: Store) {
        val known = Net.client(store).newCall(Net.request(store, "/api/mobile/reach").build()).execute().use {
            if (!it.isSuccessful) return
            JSONObject(it.body!!.string()).getJSONArray("addresses")
        }
        val named = (0 until known.length()).map(known::getString)
        store.addresses = (listOfNotNull(store.url) + store.addresses + named).distinct()
    }

    /** Asked again, pi-guard answers with the same access. */
    private fun fetch(store: Store): String {
        if (store.token == null) throw Failed(Problem.NOT_PAIRED) // would count as a failed login
        val answer = try {
            Net.post(store, "/api/mobile/vpn", JSONObject().put("full_tunnel", true)).use {
                if (it.code == 401) throw Failed(Problem.NOT_PAIRED)
                if (!it.isSuccessful) throw Failed(Problem.NOT_READY)
                JSONObject(it.body!!.string())
            }
        } catch (_: IOException) {
            throw Failed(Problem.AWAY)
        }
        store.vpnName = answer.optString("name").ifEmpty { null }
        store.vpnWays = answer.optJSONArray("ways")?.toString()
        store.vpnHidden = answer.optJSONArray("obfuscated")?.toString() // AmneziaWG, when the Pi has it
        return answer.getString("config").also { store.vpnConfig = it }
    }

    fun status(): Status? {
        val stats = backend?.takeIf { running }?.getStatistics(tunnel) ?: return null
        val peer = stats.peers().firstOrNull()?.let(stats::peer)
        return Status(stats.totalRx(), stats.totalTx(), peer?.latestHandshakeEpochMillis() ?: 0)
    }

    fun access(store: Store): Access? = runCatching {
        val config = Config.parse(store.vpnConfig!!.byteInputStream())
        Access(config.`interface`.addresses.first().address.hostAddress!!, config.peers.first().endpoint.get().host)
    }.getOrNull()

    /** Android runs one VPN at a time, so a second one decides what connecting here does. */
    fun otherActive(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return !running && manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private const val TAG = "PiGuardVpn"
    private val DISGUISE = setOf("Jc", "Jmin", "Jmax", "S1", "S2", "H1", "H2", "H3", "H4")
    private const val LOCAL = "local"
    private const val HOME = "10.8.0.1" // the Pi inside the tunnel
    private const val POLL = 500L
    private const val CHECK_EVERY = 20_000L
    private const val OFFLINE_CHECK = 30_000L
    private const val RETRY = 15_000L
    private const val PROBES = 3
    private const val PROBE_WAIT = 4_000 // three make 12 s; WireGuard confirms within 10
    private const val KEY_RETRY = 120_000L
}
