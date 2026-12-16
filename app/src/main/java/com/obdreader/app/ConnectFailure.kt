package com.obdreader.app

import java.io.IOException

/**
 * A connection that failed, whose [message] is already a plain sentence for the user saying which step
 * failed (#66). The raw detail (Android's own message, the adapter's reply) goes to the adapter log, not here.
 */
class ConnectFailedException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Plain failure reasons for each step of connecting (#66):
 *  1. the phone couldn't reach the adapter (Bluetooth, Wi-Fi, USB, Bluetooth LE: each says what to check);
 *  2. the phone reached the adapter, but the adapter didn't answer or stopped answering while being set up;
 *  3. the adapter answered, but the car didn't (ignition off, or a protocol the adapter can't find);
 *  4. the car answered, then went quiet before the connection was ready.
 * Pure (no Android), so the wording is checked on the computer.
 */
object ConnectFailure {
    const val BLUETOOTH_UNREACHABLE = "The phone couldn't reach the adapter over Bluetooth. Is it plugged in, " +
        "with the ignition on, and not connected to another phone or app?"
    const val ADAPTER_SILENT = "The phone reached the adapter, but the adapter didn't answer. " +
        "Unplug it for a few seconds, plug it back in and try again."
    const val ADAPTER_STOPPED = "The phone reached the adapter, but it stopped answering while it was being set up. " +
        "Unplug it for a few seconds, plug it back in and try again."
    const val NOT_AN_ADAPTER = "The phone reached the device, but it didn't answer like an OBD adapter."
    const val CAR_SILENT = "The adapter answered, but the car didn't. Is the ignition on? " +
        "If it is, the car may use a protocol this adapter can't talk."
    const val CAR_WENT_QUIET = "The car answered, then went quiet before the connection was ready. " +
        "Check the adapter is pushed fully into the port and try again."
    /** For a failure no step put into words (an unexpected error): the detail is in the adapter log. */
    const val UNKNOWN = "Couldn't connect to the adapter. The adapter log has the details."

    /**
     * The sentence to show for a failed connection: the [ConnectFailedException]'s own message, else by how
     * far it got ([carAnswered]: the adapter was set up and the car had answered).
     */
    fun reasonFor(e: Throwable, carAnswered: Boolean): String = when {
        e is ConnectFailedException -> e.message ?: UNKNOWN
        carAnswered -> CAR_WENT_QUIET
        else -> UNKNOWN
    }

    /**
     * The sentence for a failure while setting the adapter up ([Elm327Link]): before any reply from the
     * adapter ([adapterAnswered] false), after it answered, or after the car answered ([carAnswered]).
     */
    fun duringSetup(adapterAnswered: Boolean, carAnswered: Boolean): String = when {
        carAnswered -> CAR_WENT_QUIET
        adapterAnswered -> ADAPTER_STOPPED
        else -> ADAPTER_SILENT
    }

    /** The sentence when the car didn't answer the first request: [adapterAnswered] false means nothing did. */
    fun carSilent(adapterAnswered: Boolean): String = if (adapterAnswered) CAR_SILENT else ADAPTER_SILENT

    /** [text] as a sentence: a capital first letter and a full stop (or ? or !) at the end. */
    fun sentence(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        val capital = t.replaceFirstChar { it.uppercaseChar() }
        return if (capital.last() in ".?!") capital else "$capital."
    }
}
