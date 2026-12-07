package com.obdreader.app

/**
 * USB OBD cables: an ELM327 (or OBDLink/STN) chip behind a USB-serial chip, reached with a USB-OTG
 * cable. The rules here are pure, so they can be checked on a computer (tools/adapter_check); the
 * connection itself is [UsbElm327Connection].
 */
object UsbAdapter {
    private const val KEY_PREFIX = "usb:"

    /**
     * Serial speeds to try, most likely first: 38400 is the ELM327's own default for USB cables, OBDLink
     * cables use 115200, and some clones are set to 9600 or the faster speeds.
     */
    val BAUD_RATES = listOf(38_400, 115_200, 9_600, 230_400, 500_000)

    /**
     * What's remembered about a USB adapter (auto-connect, the automatic VIN read, saved cars): its USB
     * vendor and product. Two cables of the same model share a key, like Wi-Fi adapters on the same
     * address; telling them apart needs the serial number, which Android only gives after permission.
     */
    fun keyFor(vendorId: Int, productId: Int): String = KEY_PREFIX + "%04X:%04X".format(vendorId, productId)

    /** True for a key made by [keyFor]. */
    fun isKey(key: String?): Boolean = key?.startsWith(KEY_PREFIX) == true

    /**
     * What to call it: the name the cable gives itself, marked as USB ("OBDLink SX (USB)"), or the kind
     * of chip inside when it gives none ("USB adapter (CH340)").
     */
    fun displayName(productName: String?, chip: String): String =
        productName?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it (USB)" } ?: "USB adapter ($chip)"

    /**
     * The kind of USB-serial chip, from the driver's class name (FtdiSerialDriver → "FTDI"), for the
     * name and the log. Unknown drivers give "USB serial".
     */
    fun chipName(driverClassName: String): String = when {
        driverClassName.contains("Ftdi", ignoreCase = true) -> "FTDI"
        driverClassName.contains("Ch34", ignoreCase = true) -> "CH340"
        driverClassName.contains("Cp21", ignoreCase = true) -> "CP210x"
        driverClassName.contains("Prolific", ignoreCase = true) -> "PL2303"
        else -> "USB serial"
    }

    /**
     * True if [reply] to "ATI" came from an OBD adapter, so the serial speed is right. At a wrong speed
     * the adapter's answer arrives as garbage, or nothing arrives.
     */
    fun answersAsAdapter(reply: String): Boolean =
        reply.contains("ELM", ignoreCase = true) || reply.contains("STN", ignoreCase = true)
}

/**
 * Finds the serial speed a USB cable's adapter talks at: at each of [UsbAdapter.BAUD_RATES] it asks
 * "ATI" and listens for an ELM327 or STN answer. At a wrong speed the answer arrives as garbage, or
 * nothing does. Never sends a bare carriage return: an ELM327 repeats its last command on one, and a
 * cable powered by the car still remembers the last session's. A readable answer without the name
 * (e.g. "?" for leftovers from a wrong speed) gets one more "ATI". Pure over [Port], so it's checked
 * on a computer (tools/adapter_check).
 */
class BaudProbe(
    private val port: Port,
    private val isAborted: () -> Boolean,
    private val log: (String) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /** The serial port, as the probe needs it. */
    interface Port {
        fun setRate(rate: Int)
        fun write(bytes: ByteArray)
        /** Reads into [buf], waiting at most [timeoutMs]; returns how many bytes (0 = none came). */
        fun read(buf: ByteArray, timeoutMs: Int): Int
        /** Throws away what's waiting in the chip, where it can. */
        fun purge() {}
    }

    /**
     * The speed that got an answer, or null if none did.
     * @throws java.io.IOException when [isAborted] turns true, or the port fails.
     */
    fun find(rates: List<Int> = UsbAdapter.BAUD_RATES): Int? {
        for (rate in rates) {
            checkAborted()
            port.setRate(rate)
            drain()
            if (answersAt(rate)) return rate
        }
        return null
    }

    private fun answersAt(rate: Int): Boolean {
        repeat(ATTEMPTS) {
            port.write(ATI)
            val reply = readReply()
            log("USB adapter at $rate baud: ${printable(reply).take(LOG_CHARS)}")
            if (UsbAdapter.answersAsAdapter(reply)) return true
            if (!isReadable(reply)) return false // garbage or nothing: the wrong speed, asking again won't help
        }
        return false
    }

    /** Reads until the adapter's name and the prompt after it have come, or [REPLY_MS] passes. */
    private fun readReply(): String {
        val sb = StringBuilder()
        val buf = ByteArray(BUFFER)
        val deadline = nanoTime() + REPLY_MS * NANOS_PER_MS
        while (nanoTime() - deadline < 0) {
            checkAborted()
            val n = port.read(buf, READ_MS)
            for (i in 0 until n) sb.append((buf[i].toInt() and BYTE_MASK).toChar())
            if (isComplete(sb)) break
        }
        return sb.toString()
    }

    /** Throws away what's waiting, for at most [DRAIN_MS]: an adapter that never stops sending can't hold it up. */
    private fun drain() {
        port.purge()
        val buf = ByteArray(BUFFER)
        val deadline = nanoTime() + DRAIN_MS * NANOS_PER_MS
        while (nanoTime() - deadline < 0 && port.read(buf, READ_MS) > 0) checkAborted()
    }

    private fun checkAborted() {
        if (isAborted()) throw java.io.IOException("Connection cancelled")
    }

    companion object {
        private val ATI = "ATI\r".toByteArray(Charsets.US_ASCII)
        private const val ATTEMPTS = 2
        private const val REPLY_MS = 800L
        private const val DRAIN_MS = 300L
        private const val READ_MS = 50
        private const val BUFFER = 256
        private const val LOG_CHARS = 60
        private const val BYTE_MASK = 0xFF
        private const val NANOS_PER_MS = 1_000_000L
        private val NAMES = listOf("ELM", "STN")

        /** The adapter's name has come, and the ">" prompt after it. */
        internal fun isComplete(reply: CharSequence): Boolean {
            val name = NAMES.map { reply.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: return false
            return reply.indexOf('>', name) >= 0
        }

        /**
         * Plain text with a prompt: the adapter understood the speed, even if not the command. NUL bytes
         * don't count against it: some clones send them (Elm327Link drops them from every reply too).
         */
        internal fun isReadable(reply: String): Boolean =
            reply.contains('>') && reply.all { it == '\r' || it == '\n' || it == '\u0000' || it in ' '..'~' }

        private fun printable(reply: String) = reply.trim().map { if (it in ' '..'~') it else if (it == '\r') '|' else '·' }.joinToString("")
    }
}
