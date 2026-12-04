package com.obdreader.app

// CheckHistory.kt logs through Session; the real Session pulls in the adapter code, so the checks
// compile against this stand-in instead.
object Session {
    const val VIN_UNKNOWN = "—"
    const val VIN_NOT_REPORTED = "Not reported by this car"
    fun log(line: String) = println("log: $line")
}
