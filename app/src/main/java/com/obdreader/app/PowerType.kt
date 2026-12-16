package com.obdreader.app

/**
 * What moves the car (#70): from the car's own fuel-type value (Mode 01 PID 51) where it gives one,
 * and from the saved car ([Car.powerType]) where it doesn't. Pure, so it can be checked on a computer
 * (tools/history_check).
 *
 * [PETROL] covers every spark-ignition engine the fuel-type value names: petrol, and also ethanol,
 * methanol, LPG, CNG, propane and bi-fuel cars, which have the same engine areas (temperature,
 * misfires, emissions readiness). The car's exact fuel stays in [Session.info] ("Fuel type").
 */
enum class PowerType(val label: String) {
    PETROL("Petrol"),
    DIESEL("Diesel"),
    HYBRID("Hybrid"),
    PLUG_IN_HYBRID("Plug-in hybrid"),
    ELECTRIC("Electric"),
    /** Neither the car nor the saved car says. Screens treat it like a car with an engine. */
    UNKNOWN("Unknown");

    /** It has a high-voltage battery that drives it (hybrid, plug-in hybrid, electric). */
    val hasTractionBattery: Boolean get() = this == HYBRID || this == PLUG_IN_HYBRID || this == ELECTRIC

    /** The areas that don't exist on this kind of car (empty = all apply), before what the car reports. */
    val notApplicable: Set<CarArea>
        get() = when (this) {
            ELECTRIC -> ENGINE_AREAS
            HYBRID, PLUG_IN_HYBRID -> emptySet()
            PETROL, DIESEL, UNKNOWN -> setOf(CarArea.BATTERY_PACK)
        }

    companion object {
        /** Mode 01 PID 5B: hybrid / electric battery pack remaining (%). */
        const val BATTERY_PACK_PID = 0x5B

        /**
         * Whether the battery pack value can be read now: [connected] (fully connected, not connecting) and 5B is
         * among the car's [activePids] (the live values being read; one the car lists but never answers is taken
         * out of them). Not the same as the car listing 5B, which is what says it has a pack (see [decide]).
         */
        fun packReadable(connected: Boolean, activePids: Collection<Int>): Boolean =
            connected && BATTERY_PACK_PID in activePids

        /** Every area that needs a combustion engine. */
        private val ENGINE_AREAS = setOf(
            CarArea.ENGINE_TEMPERATURE, CarArea.ENGINE_SPEED, CarArea.MISFIRES, CarArea.EMISSIONS_READINESS, CarArea.FUEL,
        )

        /**
         * The fuel-type codes of Mode 01 PID 51 (SAE J1979 / ISO 15031-5 table, as published in the
         * public PID lists; see docs/ev-research.md). There is no plug-in hybrid code: a plug-in reports
         * a hybrid or bi-fuel code, so only the saved car can say it's a plug-in. The bi-fuel electric
         * codes (0x0F, 0x10) are cars with an engine and a battery, so they count as hybrids. The
         * hybrid codes say which mode the car is in right now (0x14 electric, 0x15 both…), so one car
         * can report several of them in one drive; all mean [HYBRID].
         */
        private val BY_FUEL_CODE: Map<Int, PowerType> = buildMap {
            for (code in listOf(0x01, 0x02, 0x03, 0x05, 0x06, 0x07)) put(code, PETROL) // petrol, methanol, ethanol, LPG, CNG, propane
            put(0x04, DIESEL)
            put(0x08, ELECTRIC)
            for (code in 0x09..0x0E) put(code, PETROL) // bi-fuel: petrol, methanol, ethanol, LPG, CNG, propane
            put(0x0F, HYBRID) // bi-fuel running on electricity
            put(0x10, HYBRID) // bi-fuel running on electricity and combustion
            for (code in 0x11..0x16) put(code, HYBRID) // hybrid petrol, ethanol, diesel, electric, both, regenerative
            put(0x17, DIESEL) // bi-fuel running on diesel
        }

        /** What a PID 51 code says ([Session.fuelType]); null = no code, "not available" (0) or a code the table doesn't have. */
        fun fromFuelCode(code: Int?): PowerType? = code?.let { BY_FUEL_CODE[it] }

        /**
         * The car's power type.
         *
         * - The car says nothing (or offline): the saved car's, else [UNKNOWN].
         * - Nothing saved: what the car says.
         * - Saved as a hybrid or plug-in hybrid: that, whatever the car says. The fuel-type value has no
         *   plug-in code, its hybrid codes follow the running mode (0x14 while driving on the battery), and
         *   a hybrid's engine computer may just report its fuel (petrol); a hybrid choice keeps the engine
         *   areas on screen, which is the safe side.
         * - Otherwise the car wins: its computer knows whether it has an engine. [PowerInfo.savedDisagrees]
         *   then says the saved choice is different, so the UI can offer to correct it.
         * - Except that a car saying electric while it lists engine values ([hasEngineValues]) has an engine:
         *   it counts as [HYBRID] (a hybrid seen in one running mode), so its engine areas stay on screen.
         *
         * @param fuelCode [Session.fuelType] of the connected car; null when offline or not reported.
         * @param saved the saved car's choice ([Car.powerType]); null or [UNKNOWN] = none.
         * @param reportsPackLife the car lists PID 5B (battery pack remaining): it has a pack to show, whatever the type.
         * @param hasEngineValues the car lists engine speed or coolant temperature (PID 0C / 05), which no pure electric car has.
         */
        fun decide(fuelCode: Int?, saved: PowerType?, reportsPackLife: Boolean = false, hasEngineValues: Boolean = false): PowerInfo {
            val reported = fromFuelCode(fuelCode)
            // what the car's answer comes to: "electric" with engine values listed is a hybrid in one running mode
            val fromCar = if (reported == ELECTRIC && hasEngineValues) HYBRID else reported
            val choice = saved?.takeIf { it != UNKNOWN }
            val (type, source) = when {
                fromCar == null -> (choice ?: UNKNOWN) to (if (choice != null) PowerInfo.Source.SAVED_CAR else PowerInfo.Source.NONE)
                choice == null -> fromCar to PowerInfo.Source.CAR
                choice == HYBRID || choice == PLUG_IN_HYBRID -> choice to PowerInfo.Source.SAVED_CAR
                else -> fromCar to PowerInfo.Source.CAR
            }
            val notApplicable = if (reportsPackLife) type.notApplicable - CarArea.BATTERY_PACK else type.notApplicable
            return PowerInfo(type, source, reported, choice, notApplicable)
        }
    }
}

/** Parts of the car that screens show as areas, tiles or checks, and that not every car has. */
enum class CarArea {
    /** Coolant and oil temperature, and the overheating alerts. */
    ENGINE_TEMPERATURE,
    /** Engine speed (RPM): the rev dial and its red line. */
    ENGINE_SPEED,
    /** Misfire counts and verdict (Mode 06). */
    MISFIRES,
    /** Emissions readiness monitors (catalyst, oxygen sensors, EVAP…). */
    EMISSIONS_READINESS,
    /** Fuel level, fuel use and economy, the range on the fuel left, fuel trims. */
    FUEL,
    /** The high-voltage battery pack: PID 5B (battery pack remaining, [ObdController.batteryPackPercent]). */
    BATTERY_PACK,
}

/**
 * The car's power type and where it came from.
 * @property type what screens go by.
 * @property source where [type] came from.
 * @property reported what the car's fuel-type value says, as it said it (null = it says nothing usable). It can
 *   differ from [type] with [source] CAR: "electric" from a car that lists engine values gives [PowerType.HYBRID].
 * @property saved the saved car's choice (null = none).
 * @property notApplicable areas this car doesn't have: hide them rather than show "—".
 */
data class PowerInfo(
    val type: PowerType,
    val source: Source,
    val reported: PowerType?,
    val saved: PowerType?,
    val notApplicable: Set<CarArea>,
) {
    enum class Source { CAR, SAVED_CAR, NONE }

    /**
     * The type taken from the car ([type], [source] CAR) differs from the saved choice: offer to change the saved
     * car to [type]. Not to [reported], which can be ELECTRIC where [type] is HYBRID.
     */
    val savedDisagrees: Boolean get() = saved != null && reported != null && type != saved
}
