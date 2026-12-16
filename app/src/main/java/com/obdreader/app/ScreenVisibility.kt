package com.obdreader.app

/**
 * Whether one of the app's screens is showing, from activity starts and stops (#77). Coming back counts at
 * once; going out of sight only once no screen has started for [hideDelayMs], so a screen rebuilt for a
 * theme change (its old copy stops before the new one starts), or a picker that flicks past, doesn't switch
 * polling to the background and back.
 *
 * Pure (no Android; times come from the caller) and not thread-safe: the controller uses it on the main thread.
 * Visible to begin with: the first screen is created before it starts.
 */
class ScreenVisibility(private val hideDelayMs: Long = HIDE_DELAY_MS) {
    companion object {
        /** Longer than a screen rebuild takes; short next to the seconds polling saves out of sight. */
        const val HIDE_DELAY_MS = 700L
    }

    private var started = 0
    /** When to go out of sight if no screen starts meanwhile; null = nothing pending. */
    private var hideAtMs: Long? = null

    var isVisible = true
        private set

    /** A screen started at [nowMs]. @return true if that made the app visible again. */
    fun started(@Suppress("UNUSED_PARAMETER") nowMs: Long): Boolean {
        started++
        hideAtMs = null
        if (isVisible) return false
        isVisible = true
        return true
    }

    /**
     * A screen stopped at [nowMs]. Floored at 0: a screen that started before the counting began can stop
     * without having been counted.
     * @return the delay after which to call [hideIfDue], or null when nothing needs checking.
     */
    fun stopped(nowMs: Long): Long? {
        started = maxOf(0, started - 1)
        if (started > 0 || !isVisible) return null
        hideAtMs = nowMs + hideDelayMs
        return hideDelayMs
    }

    /** Go out of sight if no screen has started since the stop that asked for this check. @return true if it did. */
    fun hideIfDue(nowMs: Long): Boolean {
        val at = hideAtMs ?: return false
        if (started > 0 || nowMs < at) return false
        hideAtMs = null
        isVisible = false
        return true
    }
}
