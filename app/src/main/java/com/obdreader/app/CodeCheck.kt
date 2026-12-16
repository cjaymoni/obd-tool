package com.obdreader.app

/**
 * The driving-alert code check, spread over three requests (check-engine light, stored codes,
 * pending codes) so live values keep flowing between them.
 *
 * The three readings only mean something together: anything that changes the codes in between (a
 * clear, a full scan) or a long gap (live data paused, a laptop using the adapter) makes the first
 * ones stale. Call [cancel] then; a check whose steps are more than [maxAgeMs] apart starts over by
 * itself (and calls [onStale]). Mixing a
 * "light on" from before a clear with codes from after it would raise a false alert.
 *
 * Pure (no Android) and not thread-safe: the controller uses it from the adapter thread only.
 */
class CodeCheck(
    private val periodMs: Long = PERIOD_MS,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val onStale: () -> Unit = {},
) {

    companion object {
        /** How often to look for new fault codes while driving. */
        const val PERIOD_MS = 20_000L
        /**
         * Longest gap between two steps before the readings count as stale (live data paused, a laptop
         * on the bridge). A slow car can take 6 s for a step plus 2 s for the live value in between.
         */
        const val MAX_AGE_MS = 15_000L
        /** What two FF filler bytes decode to: never a real code. */
        const val FILLER_CODE = "U3FFF"
        /** The longest wait for a code list (03 / 07) or the light (0101): live values pause this long at worst. */
        const val CODES_TIMEOUT_MS = 6_000L
        const val MIL_TIMEOUT_MS = 4_000L

        /**
         * A Mode 01 PID 01 reply → (check-engine light on?, stored code count), or null if unreadable.
         * Every computer answers for itself (a gearbox too): the light is on if any says so, and the
         * counts add up. Filler (FF, "light on, 127 codes") isn't an answer.
         */
        fun milFrom(reply: String): Pair<Boolean, Int>? {
            val answers = ObdParser.allData(reply, "4101")
            if (answers.isEmpty()) return null
            return Pair(answers.any { it[0] and 0x80 != 0 }, answers.sumOf { it[0] and 0x7F })
        }
    }

    /** The three readings of one finished check, as of [startedMs]. */
    data class Result(val milOn: Boolean?, val stored: List<String>, val pending: List<String>, val startedMs: Long)

    private var step = 0
    private var startedMs = 0L
    private var lastStepMs = 0L
    private var milOn: Boolean? = null
    private var stored: List<String> = emptyList()
    /** When the last check started; null = never, so one is due now. */
    private var lastStartMs: Long? = null

    val isRunning get() = step > 0

    /** True if a check is under way or one is due at [nowMs]. */
    fun isDue(nowMs: Long): Boolean = isRunning || lastStartMs.let { it == null || nowMs - it >= periodMs }

    /** Drop the check in progress (its readings may be outdated). The next one starts on schedule. */
    fun cancel() { step = 0 }

    /** Forget everything, e.g. for a new connection: a check is due straight away. */
    fun reset() { cancel(); lastStartMs = null }

    /**
     * Send the next request of the check, starting one if needed (call only when [isDue]).
     * @param send sends a command with a reply timeout and returns the raw reply.
     * @return the readings once the third request is answered, otherwise null.
     * @throws Exception whatever [send] or parsing throws; the check is cancelled first.
     */
    fun step(send: (String, Long) -> String, isCan: Boolean, nowMs: Long): Result? {
        if (isRunning && nowMs - lastStepMs > maxAgeMs) { cancel(); onStale() }
        if (!isRunning) { startedMs = nowMs; lastStartMs = nowMs; milOn = null; stored = emptyList() }
        lastStepMs = nowMs
        try {
            // a module answering with FF filler would otherwise show up as a "new" code
            when (step) {
                0 -> { milOn = milFrom(send("0101", MIL_TIMEOUT_MS))?.first; step = 1; return null }
                1 -> { stored = ObdParser.parseDtcs(send("03", CODES_TIMEOUT_MS), "43", isCan) - FILLER_CODE; step = 2; return null }
            }
            val pending = ObdParser.parseDtcs(send("07", CODES_TIMEOUT_MS), "47", isCan) - FILLER_CODE
            step = 0
            return Result(milOn, stored, pending, startedMs)
        } catch (e: Exception) {
            cancel()
            throw e
        }
    }
}
