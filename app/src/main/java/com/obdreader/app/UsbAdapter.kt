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
