package com.obdreader.app

import java.io.IOException

/**
 * Whether the adapter is fit to read from after a laptop used the bridge. The bridge puts echo, spaces,
 * headers and filters back ([ObdLink.restoreFormat]); when that stops part-way, replies would be read in the
 * laptop's format, so a code scan could save wrong codes. The controller then ends the connection like a
 * dropped link (the reconnect's reset puts everything back) and, until that lands, skips adapter work.
 */
object FormatGuard {
    /** Shown when the user asked for something while the adapter is still half put back. */
    const val NOT_READY_MESSAGE = "The adapter isn't answering clearly yet; try again in a moment"
    /** The reason the connection ends after a restore that stopped part-way. */
    const val RESTORE_FAILED = "The adapter stopped answering clearly after the laptop disconnected"

    /**
     * Before any adapter work (worker thread).
     * @param tell gets [NOT_READY_MESSAGE] when the work must be skipped; null to skip quietly (automatic work).
     * @return true when [link] may be read from.
     */
    fun ready(link: ObdLink, tell: ((String) -> Unit)?): Boolean {
        if (!link.formatRestorePending) return true
        tell?.invoke(NOT_READY_MESSAGE)
        return false
    }

    /**
     * After the bridge's restore has run (worker thread, so it can't be still running).
     * @return the error that ends the connection, or null when the adapter is back as the app needs it.
     */
    fun restoreFailure(link: ObdLink): IOException? =
        if (link.formatRestorePending) IOException(RESTORE_FAILED) else null
}
