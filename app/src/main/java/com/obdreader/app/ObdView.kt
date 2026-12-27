package com.obdreader.app

/**
 * The contract between the two halves of the app:
 *
 *  - [ObdController] (functionality) talks to the adapter and fills [Session].
 *  - The screen (MainActivity, UI) implements this interface and draws what changed.
 *
 * Every callback is delivered on the MAIN thread, and only while a screen is attached.
 * Callbacks say *what* changed; the data itself is read from [Session] / [ObdController]
 * (see CLAUDE.md, "Data the UI can display"). All methods have empty defaults, so the UI
 * only overrides what it shows.
 *
 * Changing this file affects both sides: agree on changes before making them.
 */
interface ObdView {
    /** Connection state changed. [detail] is an optional status line (e.g. why it went offline). */
    fun onStateChanged(state: ObdController.State, detail: String?) {}

    /** A connection attempt failed; [reason] is a human-readable explanation. */
    fun onConnectFailed(reason: String) {}

    /** The set of live values to show changed (after connecting, or a PID stopped answering). */
    fun onLivePidsChanged(pids: List<Pid>) {}

    /** A new reading. [value] null = no reading ("—"); [extra] = optional second line. */
    fun onLiveValue(pid: Pid, value: Double?, extra: String?) {}

    /** Live polling started or stopped (also read [Session.liveOn] / [Session.bridgeBusy]). */
    fun onLiveRunningChanged(running: Boolean) {}

    /** [Session.mil] changed (check-engine light, code counts). */
    fun onMilChanged() {}

    /** [Session.codes] / [Session.permanent] changed after a scan. */
    fun onCodesChanged() {}

    /** A code scan started (true) or finished (false). */
    fun onScanRunning(running: Boolean) {}

    /** Clearing codes finished. [reply] is the adapter's raw answer (useful when ok = false). */
    fun onCodesCleared(ok: Boolean, reply: String) {}

    /** [Session.freeze] changed. */
    fun onFreezeChanged() {}

    /** Vehicle info changed: [Session.vin], battery, info, readiness, ecu, supported. */
    fun onVehicleChanged() {}

    /** Reading VIN / computer IDs started (true) or finished (false). */
    fun onEcuReadRunning(running: Boolean) {}

    /** Wi-Fi bridge state changed ([Session.bridge], [Session.bridgeBusy]). */
    fun onBridgeChanged() {}

    /** New lines in the adapter log ([Session.logText]). */
    fun onLogChanged() {}

    /** A short message for the user (e.g. "A laptop is using the adapter"). */
    fun onMessage(text: String) {}

    /** [Session.modules] changed: which computers in the car answer. */
    fun onModulesChanged() {}

    /** Reading Mode 06 test results started (true) or finished (false). */
    fun onTestsRunning(running: Boolean) {}

    /** [Session.tests] changed. */
    fun onTestsChanged() {}

    /** Trip computer figures changed ([ObdController.trip]); at most about once a second. */
    fun onTripChanged() {}

    /** Recording started or stopped ([ObdController.isRecording], [ObdController.recordings]). */
    fun onRecordingChanged() {}

    /** A check was saved, deleted or codes were cleared ([ObdController.checkHistory]). */
    fun onHistoryChanged() {}

    /**
     * A 12V battery check started, moved on, finished or was stopped: [ObdController.battery12VProgress] (about once
     * a second at most, null once it's over) and [ObdController.battery12VResult]. A saved result also sends
     * [onHistoryChanged].
     */
    fun onBattery12VChanged() {}

    /** An alert started, changed or ended ([Session.alerts], newest first). */
    fun onAlertsChanged() {}

    /**
     * The saved-car list or the current car changed: [ObdController.cars], [ObdController.currentCar],
     * or whether the connected car is one that isn't saved ([ObdController.unsavedCarConnected]).
     * Also sent after connecting, once the VIN is read and on disconnecting, so the UI needs no other
     * callback to follow which car is current.
     */
    fun onCarsChanged() {}
}
