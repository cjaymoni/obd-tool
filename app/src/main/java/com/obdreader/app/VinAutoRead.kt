package com.obdreader.app

/**
 * Reading the VIN by itself shortly after connecting, so fault codes the car maker defines can be
 * described (see [DtcDescriptions]) without the user tapping "Read VIN & computer IDs".
 *
 * The VIN is a long multi-part reply, which can make cheap clone adapters restart. It's sent to the
 * engine computer only ([ObdLink.engineOnly]), which avoids most of that, and if an adapter still
 * drops out during the read it's remembered and never asked again by itself (a restart on every
 * connect would turn into a reconnect loop). The user can still read it from the menu.
 *
 * Pure rules; [ObdController] does the requests and [AutoConnect] stores the adapters to skip.
 */
object VinAutoRead {
    /** Wait this long after connecting, so the first live values reach the screen first. */
    const val DELAY_MS = 1_500L
    /** A link lost this soon after the read started counts as caused by it. */
    const val RISK_WINDOW_MS = 10_000L
    /** Long enough for a slow car's multi-part reply. */
    const val TIMEOUT_MS = 8_000L

    /**
     * Whether to read the VIN now.
     * @param vinKnown the VIN (or "not reported") is already there, e.g. after a same-car reconnect.
     * @param adapterSkipped this adapter dropped out during an earlier automatic read.
     * @param bridgeBusy a laptop is using the adapter.
     */
    fun shouldRead(vinKnown: Boolean, adapterSkipped: Boolean, bridgeBusy: Boolean): Boolean =
        !vinKnown && !adapterSkipped && !bridgeBusy

    /**
     * True if [reply] shows the adapter restarted instead of answering: it prints its start-up
     * banner ("ELM327 v1.5") or a low-voltage reset notice.
     */
    fun adapterRestarted(reply: String): Boolean =
        reply.contains("ELM327", ignoreCase = true) || reply.contains("LV RESET", ignoreCase = true)

    /** Whether a link lost at [lostAtMs] is blamed on a VIN read that started at [readStartedMs] (0 = none). */
    fun lossCausedByRead(readStartedMs: Long, lostAtMs: Long): Boolean =
        readStartedMs > 0 && lostAtMs >= readStartedMs && lostAtMs - readStartedMs <= RISK_WINDOW_MS

    /**
     * The VIN from a PID 02 reply ([vinReply] null if the car doesn't list it).
     * @return the VIN, or [Session.VIN_NOT_REPORTED] if there's none or the reply is unreadable.
     */
    fun vinFrom(vinReply: String?): String = vinReply?.let { ObdParser.parseVin(it) } ?: Session.VIN_NOT_REPORTED

    /** Ask for PID 02 only if the car lists it, or lists nothing (some cars don't answer 0900). */
    fun shouldAskVin(supported: Set<Int>): Boolean = supported.isEmpty() || 0x02 in supported
}
