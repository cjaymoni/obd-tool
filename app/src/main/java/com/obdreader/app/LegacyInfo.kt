package com.obdreader.app

/**
 * Mode 09 answers (VIN, calibration IDs) from an older (non-CAN) car.
 *
 * Every module on an older car answers these (there is no engine-only addressing as on CAN), each in
 * numbered lines of 4 bytes. With headers off nothing says which module sent which line, and a late or
 * lost line can glue two modules' answers into one plausible-looking VIN. So the app asks with headers
 * on and sorts the lines by the module's source address first; each module's lines are then read with
 * the usual rules ([VinAutoRead.vinFrom], [ObdParser.parseAscii]).
 *
 * Pure: [ObdController] does the requests.
 */
object LegacyInfo {

    /**
     * A reply read with headers on, split by module.
     * @property byModule per source address (lowest first, so the engine at 10 leads), that module's
     *   frames in the headers-off layout, one per line.
     * @property damaged frames left out because they were cut off or their check byte was wrong.
     */
    data class ModuleLines(val byModule: Map<String, String>, val damaged: Int)

    /** Split [reply] (headers on) by module. [protocol] is the ATDPN number, for the frame layout. */
    fun moduleLines(reply: String, protocol: String?): ModuleLines {
        val byModule = sortedMapOf<String, MutableList<String>>()
        var damaged = 0
        for (m in Diagnostics.messages(reply, isCan = false, is29bit = false, protocol = protocol)) {
            if (!m.complete) { damaged++; continue }
            byModule.getOrPut(m.header) { mutableListOf() } += m.data.joinToString("") { "%02X".format(it) }
        }
        return ModuleLines(byModule.mapValues { it.value.joinToString("\r") }, damaged)
    }

    /**
     * The VIN to keep from a PID 02 reply read with headers on, with [VinAutoRead.vinFrom]'s rules:
     * the first module (by address) with a whole VIN; null if none has one and anything went wrong (a
     * damaged frame, an error, no answer); "not reported" only if every module answered with padding.
     */
    fun vin(reply: String, protocol: String?): String? {
        val lines = moduleLines(reply, protocol)
        val perModule = lines.byModule.values.map(VinAutoRead::vinFrom)
        perModule.firstOrNull { it != null && it != Session.VIN_NOT_REPORTED }?.let { return it }
        if (lines.damaged > 0 || ObdParser.hasErrorLine(reply) || perModule.isEmpty()) return null
        return if (perModule.all { it == Session.VIN_NOT_REPORTED }) Session.VIN_NOT_REPORTED else null
    }

    /** Text items (calibration IDs, ECU name) of Mode 09 [pid] in a reply read with headers on, every module's. */
    fun ascii(reply: String, pid: Int, protocol: String?): List<String> =
        moduleLines(reply, protocol).byModule.values.flatMap { ObdParser.parseAscii(it, pid, isCan = false) }.distinct()
}
