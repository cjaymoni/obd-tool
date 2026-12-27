package com.obdreader.app

/**
 * The battery checks' own log, kept apart from the adapter log so the user can share it: what was read, when
 * (in ms since the check started) and what came of it. The car's VIN and the adapter's address never get in:
 * every line is cleaned as it's added ([BatteryLogCleaner]), not when it's shared. Kept in memory only, until the
 * app closes. Thread-safe.
 */
object BatteryLog {
    private const val MAX_LINES = 1_000
    private val lines = ArrayDeque<String>()

    /** @param secrets this connection's own identifiers (the VIN, the adapter's address and name), removed wherever they appear. */
    fun add(line: String, secrets: Collection<String> = emptyList()) {
        val clean = BatteryLogCleaner.clean(line, secrets)
        synchronized(lines) {
            lines.addLast(clean)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clear() = synchronized(lines) { lines.clear() }
}

/** Takes identifiers out of a log line. Pure (tools/battery_check). */
object BatteryLogCleaner {
    const val VIN_REMOVED = "[VIN removed]"
    const val ADDRESS_REMOVED = "[address removed]"

    /** A VIN as text: 17 letters and digits, never I, O or Q, with at least one of each kind. */
    private val VIN = Regex("(?<![A-Za-z0-9])(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-HJ-NPR-Za-hj-npr-z0-9]{17}(?![A-Za-z0-9])")
    private val BLUETOOTH = Regex("(?<![0-9A-Fa-f])(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f])")
    private val IP = Regex("(?<![0-9.])(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?(?![0-9.])")
    /** Shorter than this, removing it would take ordinary words out ("OBD"). */
    private const val MIN_SECRET = 5

    fun clean(line: String, secrets: Collection<String>): String {
        var out = line
        for (s in secrets.map { it.trim() }.filter { it.length >= MIN_SECRET }.sortedByDescending { it.length }) {
            val replacement = if (s.length == 17 && s.all { it.isLetterOrDigit() }) VIN_REMOVED else ADDRESS_REMOVED
            // as text, and as the hex bytes a car sends it in (with or without spaces)
            val hex = s.map { "%02X".format(it.code and 0xFF) }.joinToString("\\s?")
            out = out.replace(s, replacement, ignoreCase = true)
            out = out.replace(Regex(hex, RegexOption.IGNORE_CASE), replacement)
        }
        return out.replace(BLUETOOTH, ADDRESS_REMOVED).replace(IP, ADDRESS_REMOVED).replace(VIN, VIN_REMOVED)
    }
}
