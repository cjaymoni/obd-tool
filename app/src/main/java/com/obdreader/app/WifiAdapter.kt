package com.obdreader.app

/**
 * Where a Wi-Fi ELM327 adapter listens. Most of them make their own Wi-Fi network and answer at
 * 192.168.0.10, port 35000; some use 192.168.4.1 or another port, so the user can type it.
 * IPv4 addresses only: adapters don't have names, and a name would be looked up over mobile data
 * (the adapter's Wi-Fi has no internet), outside the connect timeout and cancel.
 *
 * Pure (no Android), so the rules can be checked on a computer.
 */
data class WifiAddress(val host: String, val port: Int) {

    /** How it's stored and compared (remembered adapter, VIN strikes): "wifi://192.168.0.10:35000". */
    val key: String get() = "$KEY_PREFIX$host:$port"

    /** For the user: "192.168.0.10:35000". */
    override fun toString(): String = "$host:$port"

    companion object {
        const val DEFAULT_HOST = "192.168.0.10"
        const val DEFAULT_PORT = 35000
        val DEFAULT = WifiAddress(DEFAULT_HOST, DEFAULT_PORT)
        private const val KEY_PREFIX = "wifi://"
        private val PORTS = 1..65535
        private val IPV4 = Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")

        /**
         * What the user typed ("192.168.0.10" or "192.168.0.10:35000"), or null if it isn't a usable
         * address. No port means [DEFAULT_PORT]. Leading zeros are dropped ("192.168.000.010").
         */
        fun parse(text: String?): WifiAddress? {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return null
            val colon = t.lastIndexOf(':')
            val host = if (colon < 0) t else t.substring(0, colon)
            val port = if (colon < 0) DEFAULT_PORT else t.substring(colon + 1).toIntOrNull() ?: return null
            val octets = ipv4(host) ?: return null
            return if (port in PORTS) WifiAddress(octets.joinToString("."), port) else null
        }

        /** The four numbers of an IPv4 address, or null. */
        internal fun ipv4(host: String): List<Int>? {
            if (!IPV4.matches(host)) return null
            val parts = host.split('.').map { it.toInt() }
            return if (parts.all { it in 0..255 }) parts else null
        }

        /** The address in a stored [key], or null if [key] isn't a Wi-Fi one (e.g. a Bluetooth address). */
        fun fromKey(key: String?): WifiAddress? =
            key?.takeIf { it.startsWith(KEY_PREFIX) }?.let { parse(it.removePrefix(KEY_PREFIX)) }
    }
}

/**
 * Picking the network to reach a Wi-Fi adapter on, from what Android says about each network.
 * Pure, so the rules can be checked on a computer; [ObdController] fills in [Candidate]s.
 */
object WifiNetworks {

    /**
     * One network the phone is on. [subnets] are its IPv4 addresses with prefix length
     * (("192.168.0.5", 24)). [isValidated] = Android checked it reaches the internet (an adapter's
     * Wi-Fi never is; a network can also be unchecked for a few seconds after joining, or behind a
     * sign-in page).
     * A VPN reports the transports of the network under it, so [isVpn] must be checked too.
     */
    data class Candidate<T>(
        val network: T,
        val isWifi: Boolean,
        val isVpn: Boolean,
        val isValidated: Boolean,
        val subnets: List<Pair<String, Int>>,
    )

    /**
     * The network to open the adapter's socket on, or null for none (then the default is used).
     * Wi-Fi only, never a VPN (an ad-blocker or work VPN over Wi-Fi looks like Wi-Fi too). Prefer the
     * one whose subnet holds the adapter's address, then one without internet (an adapter's Wi-Fi
     * has none), then the first.
     */
    fun <T> pick(networks: List<Candidate<T>>, adapter: WifiAddress): T? {
        val wifi = networks.filter { it.isWifi && !it.isVpn }
        return (wifi.firstOrNull { inSubnet(it, adapter) }
            ?: wifi.firstOrNull { !it.isValidated }
            ?: wifi.firstOrNull())?.network
    }

    /**
     * Whether to try the remembered Wi-Fi adapter at [adapter] by itself on launch: only on a Wi-Fi
     * without internet, like an adapter's own, whose subnet holds the adapter's address. Home or work
     * Wi-Fi has internet, so it isn't tried there.
     */
    fun <T> onAdapterLikeWifi(networks: List<Candidate<T>>, adapter: WifiAddress): Boolean =
        networks.any { n -> n.isWifi && !n.isVpn && !n.isValidated && inSubnet(n, adapter) }

    private fun inSubnet(n: Candidate<*>, adapter: WifiAddress) =
        n.subnets.any { (ip, prefix) -> sameSubnet(ip, adapter.host, prefix) }

    /** True if IPv4 addresses [a] and [b] share the first [prefix] bits (false for anything not IPv4). */
    internal fun sameSubnet(a: String, b: String, prefix: Int): Boolean {
        val x = WifiAddress.ipv4(a)?.let(::bits) ?: return false
        val y = WifiAddress.ipv4(b)?.let(::bits) ?: return false
        if (prefix !in 1..IPV4_BITS) return false
        val mask = (-1L shl (IPV4_BITS - prefix)) and ALL_BITS
        return (x and mask) == (y and mask)
    }

    private fun bits(o: List<Int>): Long = o.fold(0L) { acc, part -> (acc shl 8) or part.toLong() }

    private const val IPV4_BITS = 32
    private const val ALL_BITS = 0xFFFFFFFFL
}
