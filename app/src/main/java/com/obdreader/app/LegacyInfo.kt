package com.obdreader.app

/**
 * Reading Mode 09 (VIN, calibration IDs, ECU name), with what an older (non-CAN) car needs.
 *
 * Every module on an older car answers these (there is no engine-only addressing as on CAN), each in
 * numbered lines of 4 bytes. With headers off nothing says which module sent which line, and a late or
 * lost line can glue two modules' answers into one plausible-looking VIN. So the app asks with headers
 * on and sorts the lines by the module's source address first; each module's lines are then read with
 * the usual rules ([VinAutoRead.vinFrom], [ObdParser.parseAscii]).
 *
 * That needs the frames' check bytes (to tell a whole frame from a cut-off one). Some adapters don't
 * show them: [checkBytesUsable] decides that once per connection, from the 0100 reply read with headers
 * on, and then Mode 09 is read with headers off, where the strict readers refuse to guess rather than
 * mix modules up. A single headers-on reply with no whole frame at all is read again with headers off.
 *
 * Pure: the caller passes a function that sends a command and returns the reply.
 */
object LegacyInfo {

    /** Wait for an AT command (headers on / off). */
    private const val AT_TIMEOUT_MS = 4_000L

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
     * Whether this adapter's frames can be checked, from a reply to 0100 read with headers on: false
     * when frames came but none was whole (the adapter doesn't show the check byte, or shows something
     * else). No frames at all (no answer) says nothing, so true.
     */
    fun checkBytesUsable(reply0100: String, protocol: String?): Boolean {
        val lines = moduleLines(reply0100, protocol)
        return lines.damaged == 0 || lines.byModule.isNotEmpty()
    }

    /**
     * Read the VIN (Mode 09 PID 02): the VIN to keep, or null if it stays unknown (rules of
     * [VinAutoRead.vinFrom], per module on an older car).
     * @param isCan a CAN car: asked as it is, every module's answer told apart by the CAN frames.
     * @param protocol the ATDPN number, for an older car's frame layout.
     * @param checkBytesUsable see [checkBytesUsable]; false = read an older car with headers off.
     * @param send sends a command with a reply timeout and returns the raw reply; may throw.
     * @param log for a line in the adapter log (damaged frames, reading again).
     */
    fun readVin(
        isCan: Boolean, protocol: String?, checkBytesUsable: Boolean, timeoutMs: Long,
        send: (String, Long) -> String, log: (String) -> Unit,
    ): String? = when (val r = ask(VIN_REQUEST, isCan, protocol, checkBytesUsable, timeoutMs, send, log)) {
        is Reply.ByModule -> vinFrom(r.lines, r.raw)
        is Reply.Plain -> VinAutoRead.vinFrom(r.raw)
    }

    /**
     * Read a Mode 09 text item ([pid] 04 calibration IDs, 0A ECU name): every module's, one per item.
     * Parameters as for [readVin].
     */
    fun readText(
        pid: Int, isCan: Boolean, protocol: String?, checkBytesUsable: Boolean, timeoutMs: Long,
        send: (String, Long) -> String, log: (String) -> Unit,
    ): List<String> = when (val r = ask("09%02X".format(pid), isCan, protocol, checkBytesUsable, timeoutMs, send, log)) {
        is Reply.ByModule -> textFrom(r.lines, pid)
        is Reply.Plain -> ObdParser.parseAscii(r.raw, pid, isCan)
    }

    /** The VIN to keep from a 0902 reply read with headers on (see [readVin]). */
    fun vin(reply: String, protocol: String?): String? = vinFrom(moduleLines(reply, protocol), reply)

    /** Text items of Mode 09 [pid] in a reply read with headers on, every module's. */
    fun ascii(reply: String, pid: Int, protocol: String?): List<String> = textFrom(moduleLines(reply, protocol), pid)

    /** A reply as read: split by module (headers on), or plain (CAN, or an older car read headers off). */
    private sealed interface Reply {
        data class ByModule(val lines: ModuleLines, val raw: String) : Reply
        data class Plain(val raw: String) : Reply
    }

    /** Send [cmd] the way this car and adapter need (see the class comment). Headers are put back off. */
    private fun ask(
        cmd: String, isCan: Boolean, protocol: String?, checkBytesUsable: Boolean, timeoutMs: Long,
        send: (String, Long) -> String, log: (String) -> Unit,
    ): Reply {
        if (isCan || !checkBytesUsable) return Reply.Plain(send(cmd, timeoutMs))
        send("ATH1", AT_TIMEOUT_MS)
        val raw = try { send(cmd, timeoutMs) } finally { send("ATH0", AT_TIMEOUT_MS) }
        val lines = moduleLines(raw, protocol)
        if (lines.damaged == 0) return Reply.ByModule(lines, raw)
        log("$cmd: ${lines.damaged} line(s) cut off or with a wrong check byte, left out")
        if (lines.byModule.isNotEmpty()) return Reply.ByModule(lines, raw)
        // not one whole frame: most likely this adapter doesn't show check bytes after all
        log("$cmd: no whole line with headers on; asking again with headers off")
        return Reply.Plain(send(cmd, timeoutMs))
    }

    /**
     * [VinAutoRead.vinFrom]'s rules per module: the first module (by address) with a whole VIN; null if
     * none has one and anything went wrong (a damaged frame, an error, no answer); "not reported" only
     * if every module answered with padding.
     */
    private fun vinFrom(lines: ModuleLines, raw: String): String? {
        val perModule = lines.byModule.values.map(VinAutoRead::vinFrom)
        perModule.firstOrNull { it != null && it != Session.VIN_NOT_REPORTED }?.let { return it }
        if (lines.damaged > 0 || ObdParser.hasErrorLine(raw) || perModule.isEmpty()) return null
        return if (perModule.all { it == Session.VIN_NOT_REPORTED }) Session.VIN_NOT_REPORTED else null
    }

    private fun textFrom(lines: ModuleLines, pid: Int): List<String> =
        lines.byModule.values.flatMap { ObdParser.parseAscii(it, pid, isCan = false) }.distinct()

    private const val VIN_REQUEST = "0902"
}
