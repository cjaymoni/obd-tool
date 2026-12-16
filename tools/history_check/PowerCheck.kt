// Checks for the power type (#70): the rule in PowerType.kt (every PID 51 fuel-type code, the saved
// car's choice, the two disagreeing) and the saved car's power type in the history format
// (HistoryBackup.kt), including files written before it existed. Run from HistoryCheck.kt's main.

import com.obdreader.app.*

private const val NOW = 1_780_000_000_000L

internal fun powerChecks(check: (String, Boolean) -> Unit) {
    // ---- every fuel-type code (SAE J1979 PID 51 table, docs/ev-research.md)
    val expected = mapOf(
        0x00 to null,
        0x01 to PowerType.PETROL, 0x02 to PowerType.PETROL, 0x03 to PowerType.PETROL, 0x04 to PowerType.DIESEL,
        0x05 to PowerType.PETROL, 0x06 to PowerType.PETROL, 0x07 to PowerType.PETROL, 0x08 to PowerType.ELECTRIC,
        0x09 to PowerType.PETROL, 0x0A to PowerType.PETROL, 0x0B to PowerType.PETROL, 0x0C to PowerType.PETROL,
        0x0D to PowerType.PETROL, 0x0E to PowerType.PETROL, 0x0F to PowerType.HYBRID, 0x10 to PowerType.HYBRID,
        0x11 to PowerType.HYBRID, 0x12 to PowerType.HYBRID, 0x13 to PowerType.HYBRID, 0x14 to PowerType.HYBRID,
        0x15 to PowerType.HYBRID, 0x16 to PowerType.HYBRID, 0x17 to PowerType.DIESEL,
    )
    for ((code, type) in expected) {
        check("fuel code 0x%02X: %s".format(code, type?.name ?: "says nothing"), PowerType.fromFuelCode(code) == type)
    }
    check("fuel code: a code past the table says nothing", PowerType.fromFuelCode(0x18) == null && PowerType.fromFuelCode(0xFF) == null)
    check("fuel code: no code says nothing", PowerType.fromFuelCode(null) == null)
    check("fuel code: nothing is a plug-in hybrid (the table has no such code)",
        (0..255).none { PowerType.fromFuelCode(it) == PowerType.PLUG_IN_HYBRID })

    // ---- car only, saved car only, neither
    PowerType.decide(0x08, null).let {
        check("decide: the car says electric", it.type == PowerType.ELECTRIC && it.source == PowerInfo.Source.CAR && !it.savedDisagrees)
    }
    PowerType.decide(null, PowerType.PLUG_IN_HYBRID).let {
        check("decide: the car says nothing, the saved car's choice is used",
            it.type == PowerType.PLUG_IN_HYBRID && it.source == PowerInfo.Source.SAVED_CAR && it.reported == null)
    }
    PowerType.decide(0x00, PowerType.DIESEL).let {
        check("decide: 'not available' counts as saying nothing", it.type == PowerType.DIESEL && it.source == PowerInfo.Source.SAVED_CAR)
    }
    PowerType.decide(null, null).let {
        check("decide: nobody says: unknown", it.type == PowerType.UNKNOWN && it.source == PowerInfo.Source.NONE)
    }
    PowerType.decide(null, PowerType.UNKNOWN).let {
        check("decide: a saved 'unknown' counts as none", it.type == PowerType.UNKNOWN && it.saved == null && it.source == PowerInfo.Source.NONE)
    }

    // ---- disagreements
    PowerType.decide(0x11, PowerType.PLUG_IN_HYBRID).let {
        check("decide: a hybrid code and a saved plug-in: plug-in (no code for it)",
            it.type == PowerType.PLUG_IN_HYBRID && !it.savedDisagrees)
    }
    PowerType.decide(0x01, PowerType.HYBRID).let {
        check("decide: a saved hybrid wins over a petrol code (a hybrid's engine may report its fuel)",
            it.type == PowerType.HYBRID && it.source == PowerInfo.Source.SAVED_CAR && !it.savedDisagrees)
    }
    PowerType.decide(0x08, PowerType.PLUG_IN_HYBRID).let {
        check("decide: a saved plug-in wins over an electric code (engine areas stay)", it.type == PowerType.PLUG_IN_HYBRID)
    }
    PowerType.decide(0x01, PowerType.ELECTRIC).let {
        check("decide: a petrol code wins over a saved electric (the car has an engine), and says so",
            it.type == PowerType.PETROL && it.source == PowerInfo.Source.CAR && it.savedDisagrees && it.saved == PowerType.ELECTRIC)
    }
    PowerType.decide(0x08, PowerType.PETROL).let {
        check("decide: an electric code wins over a saved petrol, and says so", it.type == PowerType.ELECTRIC && it.savedDisagrees)
    }
    PowerType.decide(0x04, PowerType.PETROL).let {
        check("decide: a diesel code wins over a saved petrol", it.type == PowerType.DIESEL && it.savedDisagrees)
    }
    PowerType.decide(0x14, PowerType.PETROL).let {
        check("decide: a hybrid code wins over a saved petrol", it.type == PowerType.HYBRID && it.savedDisagrees)
    }

    PowerType.decide(0x08, null, hasEngineValues = true).let {
        check("decide: 'electric' from a car that lists engine values is a hybrid (engine areas stay)",
            it.type == PowerType.HYBRID && it.source == PowerInfo.Source.CAR && it.notApplicable.isEmpty())
        check("decide: ...and 'reported' keeps what the car said (electric)", it.reported == PowerType.ELECTRIC && !it.savedDisagrees)
    }
    PowerType.decide(0x08, PowerType.ELECTRIC, hasEngineValues = true).let {
        check("decide: a saved electric for a car that says electric but lists engine values: hybrid, and the saved choice differs",
            it.type == PowerType.HYBRID && it.savedDisagrees)
        check("decide: ...while 'reported' is still electric from the car, so the offer must name 'type'",
            it.reported == PowerType.ELECTRIC && it.source == PowerInfo.Source.CAR)
    }
    PowerType.decide(0x08, PowerType.HYBRID, hasEngineValues = true).let {
        check("decide: a saved hybrid for a car that says electric and lists engine values: hybrid, nothing to offer",
            it.type == PowerType.HYBRID && it.source == PowerInfo.Source.SAVED_CAR && !it.savedDisagrees &&
                it.reported == PowerType.ELECTRIC)
    }
    PowerType.decide(0x08, PowerType.PETROL, hasEngineValues = true).let {
        check("decide: a saved petrol for a car that says electric and lists engine values: offer hybrid",
            it.type == PowerType.HYBRID && it.source == PowerInfo.Source.CAR && it.savedDisagrees &&
                it.reported == PowerType.ELECTRIC)
    }
    check("decide: offline (no fuel code), a saved electric stays electric whatever the engine values",
        PowerType.decide(null, PowerType.ELECTRIC, hasEngineValues = true).type == PowerType.ELECTRIC)
    check("decide: 'electric' with no engine values stays electric", PowerType.decide(0x08, null, hasEngineValues = false).type == PowerType.ELECTRIC)
    check("decide: engine values don't change other codes", PowerType.decide(0x04, null, hasEngineValues = true).type == PowerType.DIESEL)

    // ---- the power type an edit saves (ObdController.addCar / updateCar)
    check("save: not asked keeps the car's own", Cars.powerTypeToSave(CarDetails("A"), PowerType.DIESEL) == PowerType.DIESEL)
    check("save: unknown clears it", Cars.powerTypeToSave(CarDetails("A", powerType = PowerType.UNKNOWN), PowerType.DIESEL) == null)
    check("save: a choice replaces it", Cars.powerTypeToSave(CarDetails("A", powerType = PowerType.ELECTRIC), PowerType.DIESEL) == PowerType.ELECTRIC)
    check("save: a new car with none, or 'unknown', saves none",
        Cars.powerTypeToSave(CarDetails("A"), null) == null && Cars.powerTypeToSave(CarDetails("A", powerType = PowerType.UNKNOWN), null) == null)

    // ---- areas that don't apply
    val engineAreas = setOf(CarArea.ENGINE_TEMPERATURE, CarArea.ENGINE_SPEED, CarArea.MISFIRES, CarArea.EMISSIONS_READINESS, CarArea.FUEL)
    check("areas: electric has none of the engine areas, and a battery pack",
        PowerType.decide(0x08, null).notApplicable == engineAreas)
    check("areas: hybrids and plug-ins have everything",
        PowerType.decide(0x11, null).notApplicable.isEmpty() && PowerType.decide(null, PowerType.PLUG_IN_HYBRID).notApplicable.isEmpty())
    check("areas: petrol, diesel and unknown have no battery pack",
        listOf(PowerType.decide(0x01, null), PowerType.decide(0x04, null), PowerType.decide(null, null))
            .all { it.notApplicable == setOf(CarArea.BATTERY_PACK) })
    check("areas: a car that lists PID 5B has a battery pack to show, whatever its type",
        PowerType.decide(null, null, reportsPackLife = true).notApplicable.isEmpty() &&
            PowerType.decide(0x08, null, reportsPackLife = true).notApplicable == engineAreas)

    // ---- what the user types
    check("details: a power type is kept", CarDetails("A", powerType = PowerType.ELECTRIC).cleaned().powerType == PowerType.ELECTRIC)
    check("details: no power type is fine", CarDetails("A").cleaned().powerType == null)

    // ---- the history format
    val withPower = Car("p", "Kona", null, null, null, null, null, 0L, powerType = PowerType.ELECTRIC)
    val noPower = Car("n", "Corolla", null, null, null, null, null, 0L)
    val encoded = HistoryBackup.encode(HistoryData(emptyList(), emptyList(), listOf(withPower, noPower)))
    check("backup: power type is stored by name", "\"power\":\"ELECTRIC\"" in encoded)
    check("backup: a car without one stores no power field", encoded.split("\"power\"").size == 2)
    val back = HistoryBackup.decode(encoded, NOW).history.cars
    check("backup: power type round trips (and none stays none)",
        back.first { it.id == "p" }.powerType == PowerType.ELECTRIC && back.first { it.id == "n" }.powerType == null)
    for (source in HistoryBackup.Source.entries) {
        val stored = HistoryBackup.decode(encoded, NOW, source).history.cars
        check("backup ($source): power type reads back", stored.first { it.id == "p" }.powerType == PowerType.ELECTRIC)
    }
    // a version-2 file from before the field: cars read with none
    val before = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"clears":[],
        "cars":[{"id":"o","name":"Old","tank":45,"lastUsed":5}]}""", NOW).history.cars.single()
    check("backup: a file from before the power type reads, with none", before.powerType == null && before.tankLitres == 45.0)
    // a version-1 file has no cars at all, and still reads
    val v1 = HistoryBackup.decode("""{"format":"obd-reader-history","version":1,"checks":[],"clears":[]}""", NOW)
    check("backup: a version-1 file still reads (no cars)", v1.history.cars.isEmpty())
    val odd = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"clears":[],
        "cars":[{"id":"a","name":"A","power":"STEAM"},{"id":"b","name":"B","power":7},{"id":"c","name":"C","power":"UNKNOWN"},
        {"id":"d","name":"D","power":"PLUG_IN_HYBRID"}]}""", NOW).history.cars
    check("backup: an unknown, garbled or 'unknown' power type is dropped, the car kept",
        odd.size == 4 && odd.take(3).all { it.powerType == null } && odd[3].powerType == PowerType.PLUG_IN_HYBRID)
    check("backup: the format version stays 2 (older apps still read the file)", HistoryBackup.VERSION == 2)
}
