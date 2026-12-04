package com.obdreader.app

/**
 * Where a Wi-Fi ELM327 adapter listens. Most of them make their own Wi-Fi network and answer at
 * 192.168.0.10, port 35000; some use 192.168.4.1 or another port, so the user can type it.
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
        private const val MAX_HOST_LENGTH = 253 // longest DNS name
        private val PORTS = 1..65535
        private val HOST_CHARS = Regex("[A-Za-z0-9.-]+")
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /**
         * What the user typed ("192.168.0.10", "192.168.0.10:35000", "obd.local:23"), or null if it
         * isn't a usable address. No port means [DEFAULT_PORT]. Only plain host names and IPv4:
         * adapters don't use IPv6, and nothing here may reach a shell or URL.
         */
        fun parse(text: String?): WifiAddress? {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return null
            val colon = t.lastIndexOf(':')
            val host = if (colon < 0) t else t.substring(0, colon)
            val port = if (colon < 0) DEFAULT_PORT else t.substring(colon + 1).toIntOrNull() ?: return null
            return if (isHost(host) && port in PORTS) WifiAddress(host.lowercase(), port) else null
        }

        /** The address in a stored [key], or null if [key] isn't a Wi-Fi one (e.g. a Bluetooth address). */
        fun fromKey(key: String?): WifiAddress? =
            key?.takeIf { it.startsWith(KEY_PREFIX) }?.let { parse(it.removePrefix(KEY_PREFIX)) }

        private fun isHost(h: String): Boolean {
            if (h.isEmpty() || h.length > MAX_HOST_LENGTH || !HOST_CHARS.matches(h)) return false
            if (h.startsWith('.') || h.endsWith('.') || h.startsWith('-') || ".." in h) return false
            // looks like an IPv4 address: each part 0–255
            if (IPV4.matches(h)) return h.split('.').all { it.toInt() in 0..255 }
            // otherwise a name, which must not be all digits and dots (e.g. "1.2.3" isn't an address)
            return h.any { it.isLetter() }
        }
    }
}
