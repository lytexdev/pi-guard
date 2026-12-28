package de.lytex

/**
 * Which way home comes next, with which key, and how long to wait for its answer. Nothing from
 * Android in here, so it is tested on its own.
 */
class VpnPlan(private val ways: Int) {
    /** [lastKey]: the key of the last exchange, otherwise the starting one. */
    class Step(val way: Int, val lastKey: Boolean)

    private var way = 0
    private var triedLast = false
    private var misses = 0

    /** For each way the last key while the Pi may still hold it, then the starting one. */
    fun next(lastKeyValid: Boolean): Step {
        if (lastKeyValid && !triedLast) {
            triedLast = true
            return Step(way, true)
        }
        triedLast = false
        if (!lastKeyValid) misses++ // with two keys to choose from, slowing down would only delay the right one
        return Step(way, false).also { way = (way + 1) % ways }
    }

    /** Quick while there is something new to try, then slower: WireGuard itself keeps asking meanwhile. */
    val wait: Long
        get() {
            val rounds = (misses - 1).coerceAtLeast(0) / ways
            return (WAY_WAIT shl rounds.coerceAtMost(4)).coerceAtMost(LONGEST_WAIT)
        }

    companion object {
        const val WAY_WAIT = 8_000L // WireGuard asks twice in it
        const val LONGEST_WAIT = 120_000L
        /** WireGuard renews its session every two minutes while connected. */
        const val STALE = 180_000L
        /** Counted from the last greeting, as on the Pi, which returns to the starting key a little later. */
        const val KEY_VALID = 190_000L
        /** More than keepalives in one check, and nothing back: the tunnel may be dead. */
        const val ONE_SIDED = 500L

        fun keyValid(greeted: Long, now: Long): Boolean = now - greeted in 0 until KEY_VALID

        /** `https://192.168.1.5:8443` as a WireGuard address, for routers that do not lead back in from inside. */
        fun localEndpoint(dashboard: String?, port: String?): String? {
            val host = dashboard?.substringAfter("://")?.substringBefore('/')?.substringBefore(':') ?: return null
            val parts = host.split('.').map { it.toIntOrNull() ?: return null }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return null
            val home = parts[0] == 192 && parts[1] == 168 || parts[0] == 172 && parts[1] in 16..31 ||
                parts[0] == 10 && !(parts[1] == 8 && parts[2] == 0) // 10.8.0.x is inside the tunnel
            return if (home && port?.toIntOrNull() != null) "$host:$port" else null
        }
    }
}
