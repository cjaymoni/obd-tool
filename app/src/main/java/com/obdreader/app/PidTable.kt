package com.obdreader.app

/**
 * Every standard (SAE J1979) Mode 01 value the app knows how to decode.
 * The car tells us which ones it supports; only those are shown and polled.
 * Order = display order (most useful first).
 */
object Pids {
    const val RPM = 0x0C
    const val SPEED = 0x0D

    private fun u16(d: IntArray, i: Int = 0) = d[i] * 256 + d[i + 1]
    private fun s16(d: IntArray, i: Int = 0): Int { val v = u16(d, i); return if (v >= 32768) v - 65536 else v }
    private fun pct(a: Int) = a * 100.0 / 255
    private fun trim(a: Int) = a / 1.28 - 100

    private fun o2Narrow(pid: Int, name: String) =
        Pid(pid, "O2 $name", "V", 3, 2, 0.0, 1.275, { it[0] / 200.0 },
            extra = { d -> if (d[1] == 0xFF) "trim not used" else "trim %.1f %%".format(trim(d[1])) })

    private fun o2Wide(pid: Int, n: Int) =
        Pid(pid, "O2 sensor $n λ", "λ", 3, 4, 0.0, 2.0, { u16(it) * 2.0 / 65536 },
            extra = { d -> "%.2f V".format(u16(d, 2) * 8.0 / 65536) })

    private fun o2WideCurrent(pid: Int, n: Int) =
        Pid(pid, "O2 sensor $n λ", "λ", 3, 4, 0.0, 2.0, { u16(it) * 2.0 / 65536 },
            extra = { d -> "%.2f mA".format(u16(d, 2) / 256.0 - 128) })

    val LIVE: List<Pid> = listOf(
        Pid(RPM, "Engine RPM", "rpm", 0, 2, 0.0, 8000.0, { u16(it) / 4.0 }),
        Pid(SPEED, "Speed", "km/h", 0, 1, 0.0, 240.0, { it[0].toDouble() }),

        // --- core engine
        Pid(0x05, "Coolant", "°C", 0, 1, -40.0, 130.0, { it[0] - 40.0 }),
        Pid(0x04, "Engine load", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x11, "Throttle", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x5C, "Oil temp", "°C", 0, 1, -40.0, 150.0, { it[0] - 40.0 }),
        Pid(0x0F, "Intake air", "°C", 0, 1, -40.0, 80.0, { it[0] - 40.0 }),
        Pid(0x0B, "Manifold pressure", "kPa", 0, 1, 0.0, 255.0, { it[0].toDouble() }),
        Pid(0x10, "Air flow (MAF)", "g/s", 1, 2, 0.0, 200.0, { u16(it) / 100.0 }),
        Pid(0x0E, "Timing advance", "°", 1, 1, -20.0, 60.0, { it[0] / 2.0 - 64 }),
        Pid(0x2F, "Fuel level", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x42, "Module voltage", "V", 2, 2, 10.0, 16.0, { u16(it) / 1000.0 }),
        Pid(0x46, "Ambient air", "°C", 0, 1, -40.0, 60.0, { it[0] - 40.0 }),
        Pid(0x33, "Barometric", "kPa", 0, 1, 50.0, 110.0, { it[0].toDouble() }),
        Pid(0x1F, "Run time", "min", 1, 2, 0.0, 120.0, { u16(it) / 60.0 }),
        Pid(0xA6, "Odometer", "km", 0, 4, 0.0, 500000.0,
            { (it[0].toLong() shl 24 or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0 }),

        // --- fuel trims and mixture
        Pid(0x06, "Short trim B1", "%", 1, 1, -25.0, 25.0, { trim(it[0]) }),
        Pid(0x07, "Long trim B1", "%", 1, 1, -25.0, 25.0, { trim(it[0]) }),
        Pid(0x08, "Short trim B2", "%", 1, 1, -25.0, 25.0, { trim(it[0]) }),
        Pid(0x09, "Long trim B2", "%", 1, 1, -25.0, 25.0, { trim(it[0]) }),
        Pid(0x44, "Commanded λ", "λ", 3, 2, 0.5, 1.5, { u16(it) * 2.0 / 65536 }),
        Pid(0x43, "Absolute load", "%", 0, 2, 0.0, 200.0, { u16(it) * 100.0 / 255 }),
        Pid(0x5E, "Fuel rate", "L/h", 2, 2, 0.0, 30.0, { u16(it) / 20.0 }),
        Pid(0x52, "Ethanol", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),

        // --- fuel pressure
        Pid(0x0A, "Fuel pressure", "kPa", 0, 1, 0.0, 765.0, { it[0] * 3.0 }),
        Pid(0x22, "Rail pressure (rel.)", "kPa", 1, 2, 0.0, 5000.0, { u16(it) * 0.079 }),
        Pid(0x23, "Rail pressure", "kPa", 0, 2, 0.0, 200000.0, { u16(it) * 10.0 }),
        Pid(0x59, "Rail pressure (abs.)", "kPa", 0, 2, 0.0, 200000.0, { u16(it) * 10.0 }),
        Pid(0x5D, "Injection timing", "°", 2, 2, -210.0, 302.0, { u16(it) / 128.0 - 210 }),
        Pid(0xA2, "Cylinder fuel rate", "mg/st", 1, 2, 0.0, 100.0, { u16(it) / 32.0 }),

        // --- throttle and pedal
        Pid(0x45, "Relative throttle", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x47, "Throttle B", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x48, "Throttle C", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x49, "Accel pedal D", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x4A, "Accel pedal E", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x4B, "Accel pedal F", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x4C, "Throttle actuator", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x5A, "Relative pedal", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),

        // --- torque
        Pid(0x61, "Demanded torque", "%", 0, 1, -125.0, 130.0, { it[0] - 125.0 }),
        Pid(0x62, "Actual torque", "%", 0, 1, -125.0, 130.0, { it[0] - 125.0 }),
        Pid(0x63, "Reference torque", "Nm", 0, 2, 0.0, 1000.0, { u16(it).toDouble() }),
        Pid(0x8E, "Friction torque", "%", 0, 1, -125.0, 130.0, { it[0] - 125.0 }),

        // --- emissions systems
        Pid(0x2C, "Commanded EGR", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x2D, "EGR error", "%", 1, 1, -100.0, 100.0, { trim(it[0]) }),
        Pid(0x2E, "Evap purge", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x32, "Evap pressure", "Pa", 1, 2, -8192.0, 8192.0, { s16(it) / 4.0 }),
        Pid(0x53, "Evap pressure (abs.)", "kPa", 2, 2, 0.0, 330.0, { u16(it) / 200.0 }),
        Pid(0x54, "Evap pressure (wide)", "Pa", 0, 2, -32768.0, 32767.0, { s16(it).toDouble() }),
        Pid(0x3C, "Catalyst B1 S1", "°C", 0, 2, -40.0, 1000.0, { u16(it) / 10.0 - 40 }),
        Pid(0x3E, "Catalyst B1 S2", "°C", 0, 2, -40.0, 1000.0, { u16(it) / 10.0 - 40 }),
        Pid(0x3D, "Catalyst B2 S1", "°C", 0, 2, -40.0, 1000.0, { u16(it) / 10.0 - 40 }),
        Pid(0x3F, "Catalyst B2 S2", "°C", 0, 2, -40.0, 1000.0, { u16(it) / 10.0 - 40 }),
        Pid(0x55, "2nd O2 short trim B1", "%", 1, 1, -100.0, 100.0, { trim(it[0]) }),
        Pid(0x56, "2nd O2 long trim B1", "%", 1, 1, -100.0, 100.0, { trim(it[0]) }),
        Pid(0x57, "2nd O2 short trim B2", "%", 1, 1, -100.0, 100.0, { trim(it[0]) }),
        Pid(0x58, "2nd O2 long trim B2", "%", 1, 1, -100.0, 100.0, { trim(it[0]) }),

        // --- oxygen sensors
        o2Narrow(0x14, "B1 S1"), o2Narrow(0x15, "B1 S2"), o2Narrow(0x16, "B1 S3"), o2Narrow(0x17, "B1 S4"),
        o2Narrow(0x18, "B2 S1"), o2Narrow(0x19, "B2 S2"), o2Narrow(0x1A, "B2 S3"), o2Narrow(0x1B, "B2 S4"),
        o2Wide(0x24, 1), o2Wide(0x25, 2), o2Wide(0x26, 3), o2Wide(0x27, 4),
        o2Wide(0x28, 5), o2Wide(0x29, 6), o2Wide(0x2A, 7), o2Wide(0x2B, 8),
        o2WideCurrent(0x34, 1), o2WideCurrent(0x35, 2), o2WideCurrent(0x36, 3), o2WideCurrent(0x37, 4),
        o2WideCurrent(0x38, 5), o2WideCurrent(0x39, 6), o2WideCurrent(0x3A, 7), o2WideCurrent(0x3B, 8),

        // --- diesel / turbo / extra sensors (A = which sensors are present)
        Pid(0x66, "MAF sensor A", "g/s", 1, 3, 0.0, 200.0, { u16(it, 1) / 32.0 }),
        Pid(0x67, "Coolant sensor 1", "°C", 0, 2, -40.0, 130.0, { it[1] - 40.0 }),
        Pid(0x68, "Intake sensor 1", "°C", 0, 2, -40.0, 80.0, { it[1] - 40.0 }),
        Pid(0x73, "Exhaust pressure", "kPa", 2, 3, 0.0, 300.0, { u16(it, 1) / 100.0 }),
        Pid(0x78, "Exhaust temp B1", "°C", 0, 3, -40.0, 1000.0, { u16(it, 1) / 10.0 - 40 }),
        Pid(0x79, "Exhaust temp B2", "°C", 0, 3, -40.0, 1000.0, { u16(it, 1) / 10.0 - 40 }),
        Pid(0x7C, "DPF temp", "°C", 0, 2, -40.0, 1000.0, { u16(it) / 10.0 - 40 }),
        Pid(0x5B, "Battery pack remaining", "%", 0, 1, 0.0, 100.0, { pct(it[0]) }),
        Pid(0x50, "Max air flow", "g/s", 0, 1, 0.0, 2550.0, { it[0] * 10.0 }),

        // --- counters
        Pid(0x21, "Distance with MIL on", "km", 0, 2, 0.0, 65535.0, { u16(it).toDouble() }),
        Pid(0x4D, "Time with MIL on", "min", 0, 2, 0.0, 65535.0, { u16(it).toDouble() }),
        Pid(0x31, "Distance since clear", "km", 0, 2, 0.0, 65535.0, { u16(it).toDouble() }),
        Pid(0x4E, "Time since clear", "min", 0, 2, 0.0, 65535.0, { u16(it).toDouble() }),
        Pid(0x30, "Warm-ups since clear", "", 0, 1, 0.0, 255.0, { it[0].toDouble() }),
    )

    val BY_ID: Map<Int, Pid> = LIVE.associateBy { it.pid }
}

/** Status PIDs that decode to text, shown on the Vehicle tab. */
object InfoPids {
    data class Info(val pid: Int, val label: String, val bytes: Int, val decode: (IntArray) -> String)

    private val OBD_STANDARDS = mapOf(
        1 to "OBD-II (California ARB)", 2 to "OBD (US EPA)", 3 to "OBD and OBD-II", 4 to "OBD-I",
        5 to "Not OBD compliant", 6 to "EOBD (Europe)", 7 to "EOBD and OBD-II", 8 to "EOBD and OBD",
        9 to "EOBD, OBD and OBD-II", 10 to "JOBD (Japan)", 11 to "JOBD and OBD-II", 12 to "JOBD and EOBD",
        13 to "JOBD, EOBD and OBD-II", 17 to "EMD", 18 to "EMD+", 19 to "HD OBD-C", 20 to "HD OBD",
        21 to "WWH OBD", 23 to "HD EOBD-I", 24 to "HD EOBD-I N", 25 to "HD EOBD-II", 26 to "HD EOBD-II N",
        28 to "OBDBr-1 (Brazil)", 29 to "OBDBr-2 (Brazil)", 30 to "KOBD (Korea)", 31 to "IOBD I (India)",
        32 to "IOBD II (India)", 33 to "HD EOBD-IV"
    )

    private val FUEL_TYPES = listOf(
        "Not available", "Petrol", "Methanol", "Ethanol", "Diesel", "LPG", "CNG", "Propane", "Electric",
        "Bi-fuel: petrol", "Bi-fuel: methanol", "Bi-fuel: ethanol", "Bi-fuel: LPG", "Bi-fuel: CNG",
        "Bi-fuel: propane", "Bi-fuel: electric", "Bi-fuel: electric + combustion", "Hybrid petrol",
        "Hybrid ethanol", "Hybrid diesel", "Hybrid electric", "Hybrid electric + combustion",
        "Hybrid regenerative", "Bi-fuel: diesel"
    )

    private fun fuelSystem(a: Int) = when (a) {
        0 -> "Not used"
        1 -> "Open loop (engine still cold)"
        2 -> "Closed loop (normal, using O2 sensors)"
        4 -> "Open loop (load or deceleration)"
        8 -> "Open loop (system fault)"
        16 -> "Closed loop (O2 sensor fault)"
        else -> "Code $a"
    }

    private fun sensors(mask: Int, banks: Int): String {
        val list = mutableListOf<String>()
        val perBank = 8 / banks
        for (bit in 0 until 8) if (mask and (1 shl bit) != 0) list += "B${bit / perBank + 1}S${bit % perBank + 1}"
        return if (list.isEmpty()) "None" else list.joinToString(", ")
    }

    val ALL = listOf(
        Info(0x03, "Fuel system", 1) { d ->
            val a = fuelSystem(d[0])
            if (d.size > 1 && d[1] != 0) "B1: $a\nB2: ${fuelSystem(d[1])}" else a
        },
        Info(0x1C, "OBD standard", 1) { d -> OBD_STANDARDS[d[0]] ?: "Code ${d[0]}" },
        Info(0x51, "Fuel type", 1) { d -> FUEL_TYPES.getOrNull(d[0]) ?: "Code ${d[0]}" },
        Info(0x13, "Oxygen sensors", 1) { d -> sensors(d[0], 2) },
        Info(0x1D, "Oxygen sensors (4 banks)", 1) { d -> sensors(d[0], 4) },
        Info(0x12, "Secondary air", 1) { d ->
            when (d[0]) { 1 -> "Upstream"; 2 -> "Downstream of catalyst"; 4 -> "From outside / off"
                8 -> "Pump on for diagnostics"; else -> "Code ${d[0]}" }
        },
        Info(0x1E, "Power take-off", 1) { d -> if (d[0] and 1 != 0) "Active" else "Inactive" },
    )
}

/** Readiness monitors decoded from Mode 01 PID 01 (or 41 for this drive cycle). */
object Readiness {
    enum class State { COMPLETE, INCOMPLETE, NOT_SUPPORTED }
    data class Monitor(val name: String, val state: State)

    /**
     * The car's readiness (Mode 01 PID 01), asked of the engine computer first: other computers answer
     * too with their own monitors (a gearbox reports one). If the engine alone gives none (an adapter
     * that can't address it), every computer is asked and the answers are combined ([merge]). On a
     * non-CAN car the first request already reaches every computer, so it's asked once. Null = no answer.
     */
    fun read(l: ObdLink): Pair<Boolean, List<Monitor>>? {
        val engine = l.engineOnly { merged(l) }
        // engine-only addressing exists on CAN only: elsewhere the first request already asked everyone
        if (engine != null || !l.isCan) return engine?.let(::decode)
        return merged(l)?.let(::decode)
    }

    private fun merged(l: ObdLink) = merge(ObdParser.allData(l.send(REQUEST), PREFIX, BYTES))

    /**
     * Several computers' readiness as one, the way SAE J1979 reads it: a monitor is supported if any
     * computer supports it, and complete only if every computer that supports it says complete (a
     * gearbox reports only "components"). Light on if any says so; stored codes add up. Null = none.
     */
    fun merge(answers: List<IntArray>): IntArray? {
        val valid = answers.filter { it.size >= BYTES }
        if (valid.isEmpty()) return null
        // bytes C and D mean different monitors on a diesel (byte B bit 3): take the kind from the
        // computer that reports the most of them (the engine), and only combine those that agree
        val kind = valid.maxBy { Integer.bitCount(it[2]) }[1] and B_DIESEL
        val out = IntArray(BYTES)
        out[1] = kind
        for (a in valid) {
            out[0] = (out[0] and MIL_BIT) or (a[0] and MIL_BIT) or
                minOf(COUNT_MASK, (out[0] and COUNT_MASK) + (a[0] and COUNT_MASK))
            // byte B: bits 0-2 supported, 4-6 incomplete (only where this one supports it)
            out[1] = out[1] or (a[1] and B_SUPPORTED) or (a[1] and ((a[1] and B_SUPPORTED) shl 4))
            if (a[1] and B_DIESEL != kind) continue
            out[2] = out[2] or a[2]               // byte C: supported
            out[3] = out[3] or (a[3] and a[2])    // byte D: incomplete, only where this one supports it
        }
        return out
    }

    private const val REQUEST = "0101"
    private const val PREFIX = "4101"
    private const val BYTES = 4
    private const val MIL_BIT = 0x80
    private const val COUNT_MASK = 0x7F
    private const val B_SUPPORTED = 0x07
    private const val B_DIESEL = 0x08

    fun decode(d: IntArray): Pair<Boolean, List<Monitor>> {
        if (d.size < 4) return false to emptyList()
        val (b, c, dd) = Triple(d[1], d[2], d[3])
        val diesel = b and 0x08 != 0
        val list = mutableListOf<Monitor>()
        fun add(name: String, availBit: Boolean, incompleteBit: Boolean) {
            list += Monitor(name, when {
                !availBit -> State.NOT_SUPPORTED
                incompleteBit -> State.INCOMPLETE
                else -> State.COMPLETE
            })
        }
        add("Misfire", b and 0x01 != 0, b and 0x10 != 0)
        add("Fuel system", b and 0x02 != 0, b and 0x20 != 0)
        add("Components", b and 0x04 != 0, b and 0x40 != 0)
        val names = if (diesel)
            listOf("NMHC catalyst", "NOx / SCR", null, "Boost pressure", null, "Exhaust gas sensor", "Particulate filter", "EGR / VVT")
        else
            listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "Oxygen sensor", "O2 sensor heater", "EGR / VVT")
        names.forEachIndexed { bit, name ->
            if (name != null) add(name, c and (1 shl bit) != 0, dd and (1 shl bit) != 0)
        }
        return diesel to list
    }
}
