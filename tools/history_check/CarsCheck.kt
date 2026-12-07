// Checks for saved cars: the matching rules (Cars.kt), the history edits (HistoryRules in
// CheckHistory.kt) and cars in the backup format (HistoryBackup.kt). Run from HistoryCheck.kt's main.

import com.obdreader.app.*

private const val VIN_A = "1HGCM82633A004352"
private const val VIN_B = "JTDKB20U793456789"
private const val ADAPTER = "00:1D:A5:68:98:8B"
private const val NOW = 1_780_000_000_000L

private fun car(id: String, vin: String? = null, adapter: String? = null, used: Long = 0, name: String = "Car $id") =
    Car(id, name, vin, null, null, null, adapter, used)

private fun check(id: Long, vin: String? = null, carId: String? = null, demo: Boolean = false, vararg codes: String) = CheckRecord(
    id = id, timeMs = id, demo = demo, vin = vin, adapter = null, milOn = null,
    dtcs = codes.map { Dtc(it, Dtc.Kind.STORED, "Engine") }, readinessComplete = null, readinessTotal = null,
    batteryV = null, coolantC = null, misfire = null, misfireCylinder = null, testsFailed = null, carId = carId,
)

private fun refusal(block: () -> Unit): String? = try { block(); null } catch (e: IllegalArgumentException) { e.message }

internal fun carChecks(check: (String, Boolean) -> Unit) {
    // ---- what the user types
    check("details: trimmed, empty make and model become none",
        CarDetails("  Corolla ", " ", "", 2012).cleaned() == CarDetails("Corolla", null, null, 2012))
    check("details: a blank name is refused with a sentence", refusal { CarDetails("   ").cleaned() } == "Give the car a name.")
    check("details: a long name is refused", refusal { CarDetails("x".repeat(41)).cleaned() }!!.contains("too long"))
    check("details: 40 characters and unicode are fine", CarDetails("Ñandú 🚗" + "x".repeat(32)).cleaned().name.length == 40)
    check("details: a long model is refused", refusal { CarDetails("A", model = "m".repeat(41)).cleaned() } != null)
    check("details: an impossible year is refused", refusal { CarDetails("A", year = 1800).cleaned() }!!.contains("between"))
    check("details: no year is fine", CarDetails("A").cleaned().year == null)
    check("details: a tank size is kept", CarDetails("A", tankLitres = 45.0).cleaned().tankLitres == 45.0)
    check("details: an impossible tank size is refused", refusal { CarDetails("A", tankLitres = 0.5).cleaned() } != null &&
        refusal { CarDetails("A", tankLitres = 900.0).cleaned() } != null)

    // ---- the connected car's VIN
    check("vin: 17 characters is a VIN", ConnectedVin.of(VIN_A) == ConnectedVin.Known(VIN_A))
    check("vin: the car said it has none", ConnectedVin.of(Session.VIN_NOT_REPORTED) == ConnectedVin.NotReported)
    check("vin: not read yet", ConnectedVin.of(Session.VIN_UNKNOWN) == ConnectedVin.NotYet)

    // ---- which saved car is connected
    val a = car("a", VIN_A, ADAPTER, used = 10)
    val noVinOld = car("n1", adapter = ADAPTER, used = 5)
    val noVinNew = car("n2", adapter = ADAPTER, used = 20)
    val cars = listOf(a, noVinOld, noVinNew)
    check("match: by VIN, whatever the adapter", Cars.match(cars, ConnectedVin.Known(VIN_A), "other") == Cars.Match.Saved(a))
    check("match: an unknown VIN is unsaved even on a known adapter, with the VIN-less car used last there as likely",
        Cars.match(cars, ConnectedVin.Known(VIN_B), ADAPTER) == Cars.Match.Unsaved(likely = noVinNew))
    check("match: a car that said it has no VIN isn't offered as likely for a VIN",
        Cars.match(listOf(noVinNew.copy(reportsNoVin = true)), ConnectedVin.Known(VIN_B), ADAPTER) == Cars.Match.Unsaved(null))
    check("match: no VIN reported: the VIN-less car used last with this adapter",
        Cars.match(cars, ConnectedVin.NotReported, ADAPTER) == Cars.Match.Saved(noVinNew))
    check("match: no VIN reported never picks a car that has a VIN",
        Cars.match(listOf(a), ConnectedVin.NotReported, ADAPTER) == Cars.Match.Unsaved(null))
    check("match: VIN not read yet: the car used last with this adapter, VIN or not",
        Cars.match(listOf(a.copy(lastUsedMs = 30), noVinNew), ConnectedVin.NotYet, ADAPTER) == Cars.Match.Saved(a.copy(lastUsedMs = 30)))
    check("match: unknown adapter is unsaved", Cars.match(cars, ConnectedVin.NotYet, null) == Cars.Match.Unsaved(null) &&
        Cars.match(cars, ConnectedVin.NotYet, "other") == Cars.Match.Unsaved(null))
    check("match: no saved cars", Cars.match(emptyList(), ConnectedVin.Known(VIN_A), ADAPTER) == Cars.Match.Unsaved(null))

    // ---- what the user may say the connected car is
    check("connect: a car without a VIN can be the connected car", Cars.refusalToConnect(noVinOld, cars, ConnectedVin.Known(VIN_B)) == null)
    check("connect: not a car with another VIN", Cars.refusalToConnect(a, cars, ConnectedVin.Known(VIN_B))!!.contains("different VIN"))
    check("connect: not when another saved car has this VIN",
        Cars.refusalToConnect(noVinOld, cars, ConnectedVin.Known(VIN_A)) == "The connected car is already saved as Car a.")
    check("connect: not a car with a VIN when the car reports none", Cars.refusalToConnect(a, cars, ConnectedVin.NotReported) != null)
    check("connect: anything while the VIN isn't read", Cars.refusalToConnect(a, cars, ConnectedVin.NotYet) == null)
    val took = Cars.connected(noVinOld, ConnectedVin.Known(VIN_B), "new-adapter", NOW)
    check("connected: takes the VIN and adapter, marked used", took.vin == VIN_B && took.adapterKey == "new-adapter" && took.lastUsedMs == NOW)
    check("connected: keeps its own VIN and adapter when none is known", Cars.connected(a, ConnectedVin.NotYet, null, NOW).let {
        it.vin == VIN_A && it.adapterKey == ADAPTER })

    check("connected: a car that reports no VIN is marked so",
        Cars.connected(noVinOld, ConnectedVin.NotReported, ADAPTER, NOW).reportsNoVin && !took.reportsNoVin)

    // ---- deciding the connected car (what the controller carries out)
    run {
        val same = Cars.matched(cars, ConnectedVin.Known(VIN_A), ADAPTER, before = "a", nowMs = NOW)
        check("decide: the same car again (reconnect after a dropout): nothing saved or moved",
            same == Cars.Outcome(null, null, "a", unsaved = false, sure = true) && !same.movesChecks)
        val found = Cars.matched(cars, ConnectedVin.Known(VIN_A), "other", before = null, nowMs = NOW)
        check("decide: found by VIN: saved as used with this adapter, new checks under it",
            found.save == a.copy(adapterKey = "other", lastUsedMs = NOW) && found.checkCarId == "a" && found.moveFrom == null)
        val overturned = Cars.matched(cars, ConnectedVin.Known(VIN_A), ADAPTER, before = "n2", nowMs = NOW)
        check("decide: the VIN overturns the adapter's guess: this drive's checks move to the right car",
            overturned.moveFrom == "n2" && overturned.checkCarId == "a")
        val gone = Cars.matched(cars, ConnectedVin.Known(VIN_B), ADAPTER, before = "a", nowMs = NOW)
        check("decide: overturned to an unsaved car: checks move to none, likely car offered",
            gone == Cars.Outcome(null, "a", null, unsaved = true, likely = noVinNew) && gone.movesChecks)
        val confirmed = Cars.confirmed(noVinOld, ConnectedVin.Known(VIN_B), ADAPTER, before = "n2", nowMs = NOW)
        check("decide: the user says which car it is: it takes the VIN, and the guess's checks move to it",
            confirmed.save!!.vin == VIN_B && confirmed.moveFrom == "n2" && confirmed.checkCarId == "n1" && !confirmed.unsaved)
        val newCar = car("new")
        check("decide: a new car saved over the adapter's guess takes the guess's checks",
            Cars.confirmed(newCar, ConnectedVin.NotYet, ADAPTER, before = "n2", nowMs = NOW).let { it.moveFrom == "n2" && it.checkCarId == "new" })
        check("decide: confirming the car already chosen moves nothing",
            Cars.confirmed(a, ConnectedVin.Known(VIN_A), ADAPTER, before = "a", nowMs = NOW).moveFrom == null)
        check("decide: not connected: no car for new checks", Cars.Outcome.NONE.checkCarId == null && !Cars.Outcome.NONE.movesChecks)

        // sure: the car is known (its fuel use is learned), not just guessed by adapter
        val guess = Cars.matched(cars, ConnectedVin.NotYet, ADAPTER, before = null, nowMs = NOW)
        check("sure: a first guess by adapter isn't", guess.checkCarId != null && !guess.sure)
        check("sure: a car found by its VIN is", found.sure && overturned.sure && same.sure)
        check("sure: a car that reports no VIN, found by adapter, is",
            Cars.matched(cars, ConnectedVin.NotReported, ADAPTER, before = null, nowMs = NOW).let { it.checkCarId != null && it.sure })
        check("sure: a car the user picked is", confirmed.sure &&
            Cars.confirmed(newCar, ConnectedVin.NotYet, ADAPTER, before = "n2", nowMs = NOW).sure)
        check("sure: a picked car found again without a VIN (reconnect after a dropout) stays sure",
            Cars.matched(cars, ConnectedVin.NotYet, ADAPTER, before = guess.checkCarId, nowMs = NOW, beforeSure = true).sure)
        check("sure: a guess found again without a VIN stays a guess",
            !Cars.matched(cars, ConnectedVin.NotYet, ADAPTER, before = guess.checkCarId, nowMs = NOW, beforeSure = false).sure)
        check("sure: another car's sureness doesn't carry over",
            !Cars.matched(cars, ConnectedVin.NotYet, ADAPTER, before = "someone-else", nowMs = NOW, beforeSure = true).sure)
        check("sure: an unsaved car or no car isn't", !gone.sure && !Cars.Outcome.NONE.sure)
        val alone = car("solo", adapter = "solo-adapter", used = 1)
        check("sure: the only saved car is, before the VIN is read",
            Cars.matched(listOf(alone), ConnectedVin.NotYet, "solo-adapter", before = null, nowMs = NOW).let { it.checkCarId == "solo" && it.sure })
        val movedAway = car("b", adapter = "other-adapter", used = 2)
        check("sure: not with two saved cars, even when only one was used last with this adapter (the other may have used it before)",
            Cars.matched(listOf(alone, movedAway), ConnectedVin.NotYet, "solo-adapter", before = null, nowMs = NOW)
                .let { it.checkCarId == "solo" && !it.sure })
        check("sure: a shared adapter's guess isn't, even for the car used last with it",
            Cars.matched(cars + alone, ConnectedVin.NotYet, ADAPTER, before = null, nowMs = NOW).let { it.checkCarId == "n2" && !it.sure })
    }

    // ---- which checks a car takes
    check("claims: an unassigned check with its VIN, from any time", Cars.claims(a, check(1, VIN_A), sinceMs = null))
    check("claims: a check without a VIN only from this connection",
        Cars.claims(a, check(NOW, null), NOW) && !Cars.claims(a, check(NOW - 1, null), NOW) && !Cars.claims(a, check(NOW, null), null))
    check("claims: never a check with another VIN", !Cars.claims(a, check(NOW, VIN_B), NOW))
    check("claims: never a demo check or one under another car",
        !Cars.claims(a, check(NOW, VIN_A, demo = true), NOW) && !Cars.claims(a, check(NOW, VIN_A, carId = "x"), NOW))
    check("hold: by hand, a check without a VIN can go under any car", Cars.canHold(a, check(1)))
    check("hold: not a check with another VIN, nor a demo check", !Cars.canHold(a, check(1, VIN_B)) && !Cars.canHold(a, check(1, demo = true)))

    // ---- history edits
    val h = HistoryData(
        checks = listOf(check(100, VIN_A), check(200), check(NOW + 1), check(NOW + 2, VIN_B), check(NOW + 3, demo = true)),
        clears = listOf(CodeClear(150, listOf("P0301"), false), CodeClear(NOW + 5, listOf("P0420"), false), CodeClear(NOW + 6, listOf("P0171"), true)),
    )
    val saved = HistoryRules.withCar(h, a, claimSinceMs = NOW)
    check("save car: added", saved.cars == listOf(a))
    check("save car: takes its VIN's old check and this drive's check without VIN",
        saved.checks.map { it.carId } == listOf("a", null, "a", null, null))
    check("save car: takes this drive's real clears only", saved.clears.map { it.carId } == listOf(null, "a", null))
    val renamed = HistoryRules.withCar(saved, a.copy(name = "Mum's"), null)
    check("save car: same id replaces it, checks stay", renamed.cars.single().name == "Mum's" && renamed.checks == saved.checks)
    check("save car: without a connection, only by VIN",
        HistoryRules.withCar(h, a, null).checks.map { it.carId } == listOf("a", null, null, null, null))

    val moved = HistoryRules.movedSince(saved, NOW, from = "a", to = "b")
    check("move: this drive's checks and clears move, older ones stay",
        moved.checks.map { it.carId } == listOf("a", null, "b", null, null) && moved.clears.map { it.carId } == listOf(null, "b", null))
    check("move: to no car", HistoryRules.movedSince(saved, NOW, "a", null).checks.count { it.carId == "a" } == 1)

    val kept = HistoryRules.withoutCar(saved, "a", deleteChecks = false)
    check("delete car, keep checks: car gone, its checks without a car",
        kept.cars.isEmpty() && kept.checks.size == 5 && kept.checks.all { it.carId == null } && kept.clears.all { it.carId == null })
    val gone = HistoryRules.withoutCar(saved, "a", deleteChecks = true)
    check("delete car with checks: its checks and clears go, the rest stay", gone.checks.map { it.id } == listOf(200L, NOW + 2, NOW + 3) &&
        gone.clears.size == 2)
    check("delete car: an unknown id changes nothing", HistoryRules.withoutCar(saved, "zzz", true) == saved)

    check("assign: a check without a VIN goes under a car",
        HistoryRules.withCheckUnder(saved, 200, "a").checks.first { it.id == 200L }.carId == "a")
    check("assign: and back to none", HistoryRules.withCheckUnder(saved, 100, null).checks.first { it.id == 100L }.carId == null)
    check("assign: refused for another VIN, with a sentence",
        refusal { HistoryRules.withCheckUnder(saved, NOW + 2, "a") } == "That check was made on a car with another VIN.")
    check("assign: refused for a demo check", refusal { HistoryRules.withCheckUnder(saved, NOW + 3, "a") }!!.contains("demo"))
    check("assign: refused for a missing check or car",
        refusal { HistoryRules.withCheckUnder(saved, 999, "a") } != null && refusal { HistoryRules.withCheckUnder(saved, 200, "nope") } != null)

    // ---- carrying out a decision
    run {
        // the adapter guessed car n2; a check (NOW+1) and a clear (NOW+2) went under it; an older n2 check stays
        val guess = HistoryData(
            checks = listOf(check(100, carId = "n2"), check(NOW + 1, carId = "n2"), check(NOW + 3)),
            clears = listOf(CodeClear(NOW + 2, listOf("P0301"), false, "n2")),
            cars = listOf(noVinNew, a))
        val toA = HistoryRules.applied(guess, Cars.matched(guess.cars, ConnectedVin.Known(VIN_A), ADAPTER, "n2", NOW), sinceMs = NOW)
        check("apply: overturned: this drive's checks and clears move to the right car, older ones stay",
            toA.checks.map { it.carId } == listOf("n2", "a", "a") && toA.clears.single().carId == "a")
        val toNone = HistoryRules.applied(guess, Cars.matched(guess.cars, ConnectedVin.Known(VIN_B), ADAPTER, "n2", NOW), NOW)
        check("apply: overturned to an unsaved car: this drive's checks go under none",
            toNone.checks.map { it.carId } == listOf("n2", null, null) && toNone.cars == guess.cars)
        val fresh = car("new")
        val saved = HistoryRules.applied(guess, Cars.confirmed(fresh, ConnectedVin.Known(VIN_B), ADAPTER, "n2", NOW), NOW)
        check("apply: a new car saved over the guess: added, and takes all of this drive's checks",
            saved.cars.any { it.id == "new" && it.vin == VIN_B } && saved.checks.map { it.carId } == listOf("n2", "new", "new") &&
                saved.clears.single().carId == "new")
        check("apply: nothing to do changes nothing", HistoryRules.applied(guess, Cars.Outcome.NONE, NOW) == guess)
    }

    // ---- diff and comebacks per car
    run {
        val checks = listOf(check(1_000, carId = "a", codes = arrayOf("P0301")), check(2_000, carId = "b", codes = arrayOf("P0420")),
            check(3_000, carId = "a", codes = arrayOf("P0301", "P0171")))
        check("diff: against the same saved car's last check, not another car's",
            HistoryRules.diff(checks, checks[2]) == CheckDiff(listOf("P0171"), emptyList(), listOf("P0301")))
        check("diff: first check of a car", HistoryRules.diff(checks, checks[1]) == null)
        check("diff: old checks without a car still compare by VIN",
            HistoryRules.diff(listOf(check(1, VIN_A), check(2, VIN_B), check(3, VIN_A)), check(3, VIN_A))!!.stillThere.isEmpty() &&
                HistoryRules.diff(listOf(check(1, VIN_B)), check(3, VIN_A)) == null)
        val clears = listOf(CodeClear(1_500, listOf("P0301", "P0420"), false, "a"))
        val back = HistoryRules.comebacks(checks, clears, demo = false, carId = null)
        check("comebacks: a code back on the same car counts, the same code on another car doesn't",
            back.map { it.code } == listOf("P0301") && back.single().backAtMs == 3_000L)
        check("comebacks: only the asked car's", HistoryRules.comebacks(checks, clears, false, "b").isEmpty())
        check("comebacks: clears from before cars still match any car",
            HistoryRules.comebacks(checks, listOf(CodeClear(1_500, listOf("P0420"), false)), false, null).single().code == "P0420")
        val oldClear = listOf(CodeClear(500, listOf("P0301", "P0420"), false))
        check("comebacks: per car, a clear from before cars counts when the code came back on that car",
            HistoryRules.comebacks(checks, oldClear, false, "a").map { it.code } == listOf("P0301") &&
                HistoryRules.comebacks(checks, oldClear, false, "b").map { it.code } == listOf("P0420"))
        check("comebacks: per car, another car's clear doesn't count",
            HistoryRules.comebacks(checks, listOf(CodeClear(500, listOf("P0420"), false, "a")), false, "b").isEmpty())
    }

    // ---- cars in backups
    run {
        val full = HistoryData(listOf(check(1_000, VIN_A, "a"), check(2_000)), listOf(CodeClear(1_500, listOf("P0301"), false, "a")),
            listOf(Car("a", "Mum's Corolla", VIN_A, "Toyota", "Corolla", 2012, ADAPTER, 1_000)))
        check("backup: cars and car links round trip", HistoryBackup.decode(HistoryBackup.encode(full), NOW).history == full)
        check("backup: a version-1 file still reads, with no cars", HistoryBackup.decode(
            """{"format":"obd-reader-history","version":1,"checks":[{"id":1,"time":1,"vin":"$VIN_A"}],"clears":[]}""", NOW)
            .history.let { it.cars.isEmpty() && it.checks.single().carId == null })
        check("backup: version 3 is refused as newer", try {
            HistoryBackup.decode("""{"format":"obd-reader-history","version":3,"checks":[]}""", NOW); false
        } catch (e: BackupFormatException) { e.message!!.contains("newer version") })
        val d = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[{"id":1,"time":1,"car":"ghost"}],"clears":[],
            "cars":[{"id":"a","name":"  A  ","vin":"junk","year":3000,"make":"${"m".repeat(500)}"},{"name":"no id"},{"id":"b"},
            {"id":"c","name":"C","vin":"$VIN_A"},{"id":"d","name":"D","vin":"$VIN_A"},{"id":"a","name":"dup"}]}""", NOW)
        check("backup: cars without an id or name are left out and counted", d.skipped == 2)
        check("backup: one car per id", d.history.cars.map { it.id } == listOf("a", "c", "d"))
        val first = d.history.cars.first()
        check("backup: import drops a junk VIN and year, trims and cuts texts",
            first.name == "A" && first.vin == null && first.year == null && first.make!!.length == Cars.MAX_TEXT)
        check("backup: a second car with the same VIN loses the VIN", d.history.cars[1].vin == VIN_A && d.history.cars[2].vin == null)
        check("backup: a check pointing at a missing car has none", d.history.checks.single().carId == null)
        val demoLinked = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,
            "checks":[{"id":1,"time":1,"demo":true,"car":"c"}],"clears":[{"time":2,"codes":[],"demo":true,"car":"c"}],
            "cars":[{"id":"c","name":"C","lastUsed":${NOW + 10L * 365 * 86_400_000L},"noVin":true}]}""", NOW).history
        check("backup: demo entries are never under a car", demoLinked.checks.single().carId == null && demoLinked.clears.single().carId == null)
        check("backup: import treats a last use in the future as now", demoLinked.cars.single().lastUsedMs == NOW)
        check("backup: 'reports no VIN' round trips", demoLinked.cars.single().reportsNoVin &&
            HistoryBackup.decode(HistoryBackup.encode(demoLinked), NOW).history.cars.single().reportsNoVin)
        val tanks = HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"clears":[],
            "cars":[{"id":"t","name":"T","tank":52.5},{"id":"u","name":"U","tank":9000},{"id":"v","name":"V","tank":"big"}]}""", NOW).history.cars
        check("backup: a tank size round trips", tanks[0].tankLitres == 52.5 &&
            HistoryBackup.decode(HistoryBackup.encode(HistoryData(emptyList(), emptyList(), tanks)), NOW).history.cars[0].tankLitres == 52.5)
        check("backup: import drops an impossible or garbled tank size", tanks[1].tankLitres == null && tanks[2].tankLitres == null)
        check("backup: too many cars refused", try {
            HistoryBackup.decode("""{"format":"obd-reader-history","version":2,"checks":[],"cars":[${Array(101) { "{}" }.joinToString(",")}]}""", NOW); false
        } catch (e: BackupFormatException) { true })
    }

    // ---- merging cars from another phone
    run {
        val mine = HistoryData(listOf(check(1_000, VIN_A, "a"), check(1_500, VIN_B)), emptyList(), listOf(car("a", VIN_A)))
        val theirs = HistoryData(
            listOf(check(2_000, VIN_A, "x"), check(3_000, carId = "n"), check(4_000, carId = "a")),
            listOf(CodeClear(2_500, listOf("P0301"), false, "x")),
            listOf(car("x", VIN_A, name = "theirs"), car("n", name = "new"), car("a", VIN_A, name = "same id")))
        val m = HistoryBackup.merge(mine, theirs)
        check("merge: a car with the same VIN is this phone's car, its checks follow", m.history.checks.first { it.id == 2_000L }.carId == "a" &&
            m.history.clears.single().carId == "a")
        check("merge: the same id keeps this phone's copy", m.history.cars.first { it.id == "a" }.name == "Car a")
        check("merge: a new car is added", m.carsAdded == 1 && m.history.cars.map { it.id } == listOf("a", "n") &&
            m.history.checks.first { it.id == 3_000L }.carId == "n")
        val v1 = HistoryBackup.merge(HistoryData(emptyList(), emptyList(), listOf(car("b", VIN_B))),
            HistoryData(listOf(check(5_000, VIN_B), check(6_000, VIN_B, demo = true)), emptyList()))
        check("merge: checks from a backup without cars go under the car with their VIN (not demo ones)",
            v1.history.checks.map { it.carId } == listOf("b", null))
        val full = HistoryData(emptyList(), emptyList(), (1..Cars.MAX_CARS).map { car("c$it") })
        val over = HistoryBackup.merge(full, HistoryData(listOf(check(7_000, carId = "extra")), emptyList(), listOf(car("extra"))))
        check("merge: past the car limit, the extra car's checks are kept without a car",
            over.history.cars.size == Cars.MAX_CARS && over.history.checks.single().carId == null && over.carsAdded == 0)
    }

    // ---- what the user reads
    check("summary: cars added", ImportResult(1, 0, 0, 0, carsAdded = 2).summary() == "Imported 1 check. Added 2 cars.")
    val csv = HistoryBackup.csv(listOf(check(1_000, carId = "a"), check(2_000)), java.util.TimeZone.getTimeZone("UTC"),
        listOf(car("a", name = "Mum's, Corolla"))).split("\r\n")
    check("csv: car name in the last column, quoted when needed", csv[0].endsWith(",car") && csv[1].endsWith(",\"Mum's, Corolla\"") &&
        csv[2].endsWith(","))
}
