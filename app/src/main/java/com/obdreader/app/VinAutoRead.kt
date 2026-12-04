package com.obdreader.app

/**
 * Reading the VIN by itself shortly after connecting, so fault codes the car maker defines can be
 * described (see [DtcDescriptions]) without the user tapping "Read VIN & computer IDs".
 *
 * The VIN is a long multi-part reply, which can make cheap clone adapters restart. It's sent to the
 * engine computer only ([ObdLink.engineOnly]), which avoids most of that. An adapter that still
 * restarts during the read (or just after it) gets a strike; after two in a row it isn't asked by
 * itself any more, since a restart on every connect would turn into a reconnect
 * loop. A successful read wipes its strikes, and forgetting the adapter clears everything. The
 * user can always read it from the menu.
 *
 * Pure rules; [ObdController] does the requests and [AutoConnect] stores the strikes.
 */
object VinAutoRead {
    /** Wait this long after connecting, so the first live values reach the screen first. */
    const val DELAY_MS = 1_500L
    /** A link lost this soon after the read returned still counts as caused by it. */
    const val GRACE_MS = 2_000L
    /** Long enough for a slow car's multi-part reply. */
    const val TIMEOUT_MS = 8_000L
    /** Characters in a VIN, and so bytes in a complete PID 02 answer (after any padding). */
    const val VIN_LENGTH = 17
    /** While a laptop has the adapter, look again this often. */
    const val BRIDGE_RETRY_MS = 10_000L

    /**
     * Whether to read the VIN now.
     * @param vinKnown the VIN (or "not reported") is already there, e.g. after a same-car reconnect.
     * @param adapterSkipped this adapter dropped out during earlier automatic reads.
     */
    fun shouldRead(vinKnown: Boolean, adapterSkipped: Boolean): Boolean = !vinKnown && !adapterSkipped

    /** How an adapter's reply shows it restarted instead of answering. */
    enum class Restart {
        /** It printed its start-up banner ("ELM327 v1.5"): the long reply overflowed it. */
        OVERFLOW,
        /** It reset on low supply voltage (engine cranking): not the read's fault. */
        LOW_VOLTAGE,
    }

    /** The restart [reply] shows, or null for a normal reply. */
    fun restartIn(reply: String): Restart? = when {
        reply.contains("LV RESET", ignoreCase = true) -> Restart.LOW_VOLTAGE
        reply.contains("ELM327", ignoreCase = true) -> Restart.OVERFLOW
        else -> null
    }

    /** Ask for PID 02 only if the car lists it, or lists nothing (some cars don't answer 0900). */
    fun shouldAskVin(supported: Set<Int>): Boolean = supported.isEmpty() || 0x02 in supported

    /**
     * The VIN to keep from a PID 02 reply, or null if the read failed and the VIN should stay unknown:
     * a timeout, an error, or a reply with only part of a VIN (cheap adapters drop CAN frames without
     * saying so). "Not reported" only when the car answered and the answer holds no VIN characters at
     * all (padding of 00 or FF), so a busy car or a flaky adapter doesn't label the car as having none.
     */
    fun vinFrom(vinReply: String): String? {
        ObdParser.parseVin(vinReply)?.let { return it }
        if (ObdParser.hasErrorLine(vinReply)) return null
        val lines = ObdParser.cleanLines(vinReply)
        if (lines.none { it.startsWith("4902") }) return null
        // every line, as parseVin reads it: CAN continuation frames have no "4902" of their own
        val payload = ObdParser.hexToBytes(lines.joinToString("") { if (it.startsWith("4902")) it.drop(6) else it })
        if (payload.size < VIN_LENGTH) return null // cut off: padding so far can't tell us there's no VIN
        return if (payload.all { it == 0x00 || it == 0xFF }) Session.VIN_NOT_REPORTED else null
    }

    /**
     * The strike lists after [address] got a strike: on the second in a row (one drop-out can be the
     * engine starting) it moves from [strikes] to [skipped]. Addresses are compared without case.
     */
    fun afterStrike(strikes: Set<String>, skipped: Set<String>, address: String): Pair<Set<String>, Set<String>> {
        val a = address.uppercase()
        val had = strikes.any { it.equals(a, ignoreCase = true) }
        val rest = strikes.filterNot { it.equals(a, ignoreCase = true) }.toSet()
        return if (had) rest to (skipped + a) else (rest + a) to skipped
    }

    /**
     * Which automatic VIN read, if any, a lost link is blamed on. Remembers the read in progress (or
     * the one that just returned) on one link; a loss on that link while it runs, or within
     * [GRACE_MS] after, is blamed on it, once. A loss on another link, or later, isn't.
     * Not thread-safe: the controller uses it from the adapter thread only.
     */
    class LossBlame(private val graceMs: Long = GRACE_MS) {
        private var link: Any? = null
        private var address: String? = null
        private var returnedMs = 0L

        /** The read started on [link] for the adapter at [address] (null for the demo). */
        fun started(link: Any, address: String?) { this.link = link; this.address = address; returnedMs = 0L }

        /** The read returned at [nowMs] (answered or not). */
        fun returned(nowMs: Long) { if (link != null) returnedMs = nowMs }

        /** Forget the read: whatever happens next isn't its fault (e.g. a low-voltage reset). */
        fun clear() { link = null; address = null; returnedMs = 0L }

        /** [currentLink] was lost at [nowMs]. @return the adapter address to give a strike, or null. */
        fun onLoss(currentLink: Any?, nowMs: Long): String? {
            val blamed = link != null && currentLink === link && (returnedMs == 0L || nowMs - returnedMs in 0..graceMs)
            val result = if (blamed) address else null
            clear()
            return result
        }
    }
}
