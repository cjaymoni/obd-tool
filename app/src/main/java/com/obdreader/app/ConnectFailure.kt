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
 *  4. the car answered, then the adapter dropped out before the connection was ready (a car that only goes
 *     quiet doesn't fail a connection: the adapter says NO DATA and the app carries on).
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
    const val ADAPTER_DROPPED = "The car answered, but then the adapter dropped out before the connection was ready. " +
        "Check it's pushed fully into the port and try again."
    /** For a failure no step put into words (an unexpected error): the detail is in the adapter log. */
    const val UNKNOWN = "Couldn't connect to the adapter. The adapter log has the details."

    /**
     * The sentence to show for a failed connection: the [ConnectFailedException]'s own message, else by how
     * far it got. [linkOpened]: the link was set up, which means the car had answered; an I/O error after that
     * is the adapter dropping out, anything else an unexpected error (the log has it).
     */
    fun reasonFor(e: Throwable, linkOpened: Boolean): String = when {
        e is ConnectFailedException -> e.message ?: UNKNOWN
        linkOpened && e is IOException -> ADAPTER_DROPPED
        else -> UNKNOWN
    }

    /**
     * The sentence for a failure while setting the adapter up ([Elm327Link]): before any reply from the
     * adapter ([adapterAnswered] false), after it answered, or after the car answered ([carAnswered]).
     */
    fun duringSetup(adapterAnswered: Boolean, carAnswered: Boolean): String = when {
        carAnswered -> ADAPTER_DROPPED
        adapterAnswered -> ADAPTER_STOPPED
        else -> ADAPTER_SILENT
    }

    /** The sentence when the car didn't answer the first request: [adapterAnswered] false means nothing did. */
    fun carSilent(adapterAnswered: Boolean): String = if (adapterAnswered) CAR_SILENT else ADAPTER_SILENT

    /**
     * [text] ending as a sentence: a full stop added unless it ends in one (or ? or !). The first letter is
     * left alone: a reason can start with an adapter's name ("vLinker MC+ isn't paired…").
     */
    fun sentence(text: String): String {
        val t = text.trim()
        if (t.isEmpty() || t.last() in ".?!") return t
        return "$t."
    }
}
