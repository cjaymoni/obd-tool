package com.obdreader.app

/**
 * Recent readings per PID, for graphs. Thread-safe. Keeps the last [KEEP_MS] of samples.
 * Written by the controller on every reading; the UI reads [series].
 */
object History {
    data class Sample(val timeMs: Long, val value: Double)

    const val KEEP_MS = 15 * 60 * 1000L
    private val data = HashMap<Int, ArrayDeque<Sample>>()
    private val latest = HashMap<Int, Sample>()

    fun add(pid: Int, value: Double, now: Long = System.currentTimeMillis()) = synchronized(this) {
        val q = data.getOrPut(pid) { ArrayDeque() }
        q.addLast(Sample(now, value))
        while (q.isNotEmpty() && now - q.first().timeMs > KEEP_MS) q.removeFirst()
        latest[pid] = Sample(now, value)
    }

    /** Samples for [pid] from the last [windowMs] (oldest first). */
    fun series(pid: Int, windowMs: Long = KEEP_MS): List<Sample> = synchronized(this) {
        val since = System.currentTimeMillis() - windowMs
        data[pid]?.filter { it.timeMs >= since } ?: emptyList()
    }

    /** Most recent value of [pid], or null if none within [maxAgeMs]. */
    fun latest(pid: Int, maxAgeMs: Long = 10_000): Double? = synchronized(this) {
        latest[pid]?.takeIf { System.currentTimeMillis() - it.timeMs <= maxAgeMs }?.value
    }

    fun clear() = synchronized(this) { data.clear(); latest.clear() }
}

/** A read-only snapshot of the trip computer. */
data class TripStats(
    val startedAtMs: Long,
    val durationS: Double,
    val movingS: Double,
    val idleS: Double,
    val distanceKm: Double,
    val maxSpeedKmh: Double,
    val maxRpm: Double,
    /** null when the car reports neither fuel rate (PID 5E) nor usable air flow (PID 10). */
    val fuelUsedL: Double?,
    /** Litres per 100 km over the trip (null until 0.1 km driven or no fuel data). */
    val avgLPer100km: Double?,
    /** Right now: L/100 km when moving, null when stopped (see [instantLPerHour]). */
    val instantLPer100km: Double?,
    /** Right now, in L/h (always available when fuel data is). */
    val instantLPerHour: Double?,
    /** How fuel was estimated: "fuel rate sensor", "air flow (petrol)" or null. */
    val fuelSource: String?,
) {
    val avgSpeedKmh: Double get() = if (movingS > 0) distanceKm / (movingS / 3600) else 0.0
}

/**
 * Trip computer. Integrates speed and fuel flow over time, using the latest readings.
 * The controller calls [tick] after every RPM/speed reading.
 */
object Trip {
    private var startedAt = System.currentTimeMillis()
    private var lastTick = 0L
    private var durationS = 0.0
    private var movingS = 0.0
    private var idleS = 0.0
    private var distanceKm = 0.0
    private var fuelL = 0.0
    private var fuelKnown = false
    private var maxSpeed = 0.0
    private var maxRpm = 0.0

    /** Petrol: stoichiometric air/fuel ratio and density (g/L). */
    private const val PETROL_AFR = 14.7
    private const val PETROL_DENSITY = 745.0

    fun reset() = synchronized(this) {
        startedAt = System.currentTimeMillis(); lastTick = 0L
        durationS = 0.0; movingS = 0.0; idleS = 0.0; distanceKm = 0.0
        fuelL = 0.0; fuelKnown = false; maxSpeed = 0.0; maxRpm = 0.0
    }

    /**
     * Current fuel flow in L/h and where it came from, or null.
     * Prefers the car's own fuel-rate PID; falls back to MAF for petrol cars
     * (MAF-based estimates assume the engine runs at the stoichiometric ratio).
     */
    fun fuelRate(): Pair<Double, String>? {
        History.latest(0x5E, 5_000)?.let { return it to "fuel rate sensor" }
        val maf = History.latest(0x10, 5_000) ?: return null
        val fuelType = Session.fuelType
        val petrolLike = fuelType == null || fuelType in setOf(1, 9, 17) // petrol, bi-fuel petrol, hybrid petrol
        if (!petrolLike) return null
        return maf * 3600 / (PETROL_AFR * PETROL_DENSITY) to "air flow (petrol)"
    }

    fun tick(now: Long = System.currentTimeMillis()) = synchronized(this) {
        val speed = History.latest(Pids.SPEED, 5_000) ?: 0.0
        val rpm = History.latest(Pids.RPM, 5_000) ?: 0.0
        if (lastTick != 0L) {
            val dt = ((now - lastTick) / 1000.0).coerceIn(0.0, 5.0) // ignore gaps (paused / dropped)
            durationS += dt
            distanceKm += speed * dt / 3600
            if (speed >= 1) movingS += dt else if (rpm > 300) idleS += dt
            fuelRate()?.let { (lph, _) -> if (rpm > 300) { fuelL += lph * dt / 3600; fuelKnown = true } }
        }
        lastTick = now
        if (speed > maxSpeed) maxSpeed = speed
        if (rpm > maxRpm) maxRpm = rpm
    }

    fun snapshot(): TripStats = synchronized(this) {
        val rate = fuelRate()
        val speed = History.latest(Pids.SPEED, 5_000) ?: 0.0
        TripStats(
            startedAtMs = startedAt, durationS = durationS, movingS = movingS, idleS = idleS,
            distanceKm = distanceKm, maxSpeedKmh = maxSpeed, maxRpm = maxRpm,
            fuelUsedL = if (fuelKnown) fuelL else null,
            avgLPer100km = if (fuelKnown && distanceKm >= 0.1) fuelL / distanceKm * 100 else null,
            instantLPer100km = rate?.let { if (speed > 3) it.first / speed * 100 else null },
            instantLPerHour = rate?.first,
            fuelSource = rate?.second,
        )
    }
}
