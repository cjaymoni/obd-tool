package com.obdreader.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Developer menu (long-press the app header). Owned by the functionality side.
 *
 * Plain dialogs that expose features before the UI has proper screens for them:
 * modules, codes per module, Mode 06 tests, trip computer, recording/sharing, saved cars.
 * The UI may replace these with real screens and then remove the long-press hook.
 */
object DevActions {

    private val ctl = ObdController

    fun show(a: Activity) {
        val items = listOf(
            "Connect to a Wi-Fi adapter…" to { wifi(a) },
            "Connect to a USB adapter…" to { usb(a) },
            "Scan for Bluetooth LE adapters…" to { ble(a) },
            "Demo car (older, non-CAN)…" to { legacyDemo(a) },
            "Demo electric car" to { ctl.connectDemo(electric = true) },
            "Power type" to { info(a, "Power type", power()) },
            // the same demo car answering only OBD on UDS, like some 2023 and newer US cars (#71)
            "Demo car (OBD on UDS, SAE J1979-2)" to { ctl.connectDemo(DemoLink.Bus.OBD_ON_UDS) },
            "Modules answering" to { info(a, "Modules", modules()) },
            "Codes by module" to { info(a, "Codes by module", codes()) },
            "Read codes from every computer" to {
                val why = ctl.otherComputersUnavailable
                if (why != null) info(a, "Every computer", why)
                else {
                    ctl.scanAllComputers()
                    info(a, "Every computer", "Reading… this takes a few seconds.\nOpen \"Every computer's answers\" afterwards.")
                }
            },
            "Every computer's answers" to { info(a, "Every computer", computers()) },
            "Read test results (Mode 06)" to {
                ctl.readTests()
                info(a, "Test results", "Reading… this takes a few seconds.\nOpen \"Show test results\" afterwards.")
            },
            "Show test results" to { info(a, "Test results", tests()) },
            "Misfire verdict" to { info(a, "Misfire", misfire()) },
            "Check history" to { info(a, "Check history", history()) },
            "Saved cars…" to { cars(a) },
            "Export check history" to {
                ctl.exportHistoryIntent()?.let { a.startActivity(Intent.createChooser(it, "Share check history")) }
            },
            // runs the real import (read, merge, save, message) without a file picker; importing the
            // phone's own export should add nothing
            "Re-import last export" to {
                val json = RecordingsProvider.exportsDir(a).listFiles { f -> f.name.endsWith(".json") }?.maxByOrNull { it.lastModified() }
                if (json == null) info(a, "Import", "Export the check history first.")
                else ctl.importHistory(RecordingsProvider.exportUriFor(a, json))
            },
            "Trip computer" to { info(a, "Trip", trip()) },
            "Units (${Units.Preset.of(ctl.units)?.name?.lowercase() ?: "mixed"})" to { units(a) },
            "Reset trip" to { ctl.resetTrip(); info(a, "Trip", "Trip reset.") },
            (if (ctl.isRecording) "Stop recording" else "Start recording") to {
                if (ctl.isRecording) ctl.stopRecording() else ctl.startRecording()
                info(a, "Recording", if (ctl.isRecording) "Recording to ${ctl.currentRecording?.name}" else "Recording stopped.")
            },
            "Recordings / share" to { recordings(a) },
            (if (ctl.isProbing) "Probe running… (see Log)" else "Probe extra data (Mode 21/22)…") to { probe(a) },
            "Share probe results" to {
                val intent = ctl.probeShareIntent()
                if (intent == null) info(a, "Probe", "Run the probe first.")
                else a.startActivity(Intent.createChooser(intent, "Share probe results"))
            },
        )
        AlertDialog.Builder(a)
            .setTitle("Developer tools")
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun info(a: Activity, title: String, text: String) {
        AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun modules(): String = Session.modules.ifEmpty { return "Not connected, or no module answered." }
        .joinToString("\n") { "${it.name}\n   address ${it.address} · ${it.pidCount} PIDs" }

    private fun codes(): String {
        if (Session.codes == null) return "Scan for codes first (Codes tab)."
        if (Session.dtcList.isEmpty()) return "No codes in any module."
        return codesByModule(Session.dtcList)
    }

    private fun codesByModule(list: List<Dtc>): String = list.groupBy { it.module }.entries.joinToString("\n\n") { (module, codes) ->
        module + "\n" + codes.joinToString("\n") { d ->
            val detail = d.failureType?.let { " -%02X".format(it) }.orEmpty() + if (d.warningLightOn == true) " · light on" else ""
            "   ${d.code}$detail · ${d.kind.name.lowercase()} · ${ObdController.currentCar.let { car -> DtcDescriptions.describe(d.code, Session.vin, car?.model, car?.year) }}"
        }
    }

    private fun computers(): String {
        val scan = Session.computerScan ?: return "Not read yet: \"Read codes from every computer\" first."
        val codes = if (scan.codes.isEmpty()) "" else "\n\n" + codesByModule(scan.codes)
        return scan.summary + "\n\n" + scan.lines().joinToString("\n") + codes
    }

    private fun tests(): String {
        val t = Session.tests ?: return "Not read yet."
        if (t.isEmpty()) return "The car reported no test results."
        val failed = t.count { !it.passed }
        return "${t.size} results · $failed outside limits\n\n" + t.groupBy { it.monitor }.entries.joinToString("\n\n") { (mon, list) ->
            mon + "\n" + list.joinToString("\n") { r ->
                val f = { v: Double -> Units.of(v, r.unit, r.decimals).text }
                "   ${if (r.passed) "✓" else "✗"} ${r.test}: ${f(r.value)}  (limits ${f(r.min)} to ${f(r.max)})"
            }
        }
    }

    private fun misfire(): String {
        val m = Session.misfire ?: return "Read test results first (the car must report misfire counts)."
        return "${m.verdict}\n${m.reason}\n\nCounts (${m.source}):\n" +
            m.cylinders.joinToString("\n") { (c, n) -> "   Cylinder $c: $n" + if (c == m.worstCylinder) "  ←" else "" }
    }

    private fun history(): String {
        val all = ctl.checkHistory()
        if (all.isEmpty()) return "No checks saved yet. Each \"Scan for codes\" saves one."
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        val back = ctl.comebacks()
        val carNames = ctl.cars().associate { it.id to it.name }
        return buildString {
            if (back.isNotEmpty()) {
                appendLine("Cleared but came back:")
                back.forEach { appendLine("   ${it.code} (cleared ${fmt.format(Date(it.clearedAtMs))}, back ${fmt.format(Date(it.backAtMs))})") }
                appendLine()
            }
            all.take(15).forEach { r ->
                val d = ctl.checkDiff(r)
                append(fmt.format(Date(r.timeMs)) + (if (r.demo) " (demo)" else "") + (r.carId?.let { " · ${carNames[it]}" } ?: "") + ": ")
                append(if (r.codes.isEmpty()) "no codes" else r.codes.joinToString())
                r.batteryV?.let { append(" · %.1f V".format(it)) }
                r.misfire?.let { append(" · misfire ${it.name.lowercase()}") }
                if (d != null && (d.newCodes.isNotEmpty() || d.goneCodes.isNotEmpty()))
                    append("\n      new: ${d.newCodes.ifEmpty { listOf("—") }.joinToString()} · gone: ${d.goneCodes.ifEmpty { listOf("—") }.joinToString()}")
                appendLine()
            }
        }
    }

    /** Scan for Bluetooth LE adapters and connect to one, until the device picker offers them. */
    private fun ble(a: Activity) {
        if (!ctl.hasBleScanPermissions(a)) {
            a.requestPermissions(ctl.bleScanPermissions(), BLE_PERMISSION_REQUEST)
            info(a, "Bluetooth LE", "Allow the permission, then open this again.")
            return
        }
        val found = mutableListOf<ObdController.BleFound>()
        val rows = ArrayAdapter<String>(a, android.R.layout.simple_list_item_1)
        val dialog = AlertDialog.Builder(a)
            .setTitle("Scanning…")
            .setAdapter(rows) { _, i -> found.getOrNull(i)?.let { ctl.connectBle(it.device, it.name) } }
            .setNegativeButton("Close", null)
            .setOnDismissListener { ctl.stopBleScan() }
            .create()
        val problem = ctl.startBleScan(
            onFound = { list ->
                found.clear(); found += list
                rows.clear()
                rows.addAll(list.map { "${it.name}${if (it.likelyAdapter) "  ✓" else ""}   ${it.rssi} dBm" })
            },
            onDone = { dialog.setTitle(if (found.isEmpty()) "No Bluetooth LE devices found" else "Pick the adapter") },
        )
        if (problem != null) { info(a, "Bluetooth LE", "Can't scan: ${problem.name.lowercase().replace('_', ' ')}."); return }
        dialog.show()
    }

    private const val BLE_PERMISSION_REQUEST = 7301

    /** Explain, then start the manufacturer-specific data probe (issue #5). */
    private fun probe(a: Activity) {
        if (ctl.isProbing) { info(a, "Probe", "The probe is already running. The Log tab shows how far it is."); return }
        AlertDialog.Builder(a)
            .setTitle("Probe extra data")
            .setMessage("Asks the engine and gearbox computers which extra values they report, using read-only " +
                "requests, then reads them 20 times next to the usual readings. It takes a few minutes; live values " +
                "and warnings pause meanwhile.\n\n" +
                "Engine running, parked. When the message says it's sampling, rev the engine a little in P, then, " +
                "foot on the brake, move the gear lever through R, N and D and back to P, holding each for about 10 seconds.\n\n" +
                "Run it once from cold and once after a 20-minute drive; \"Share probe results\" sends the last two runs. " +
                "They contain the car's VIN.")
            .setPositiveButton("Start") { _, _ -> ctl.probeMakerData() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Type a Wi-Fi adapter's address until the device picker offers Wi-Fi adapters. */
    private fun wifi(a: Activity) {
        val field = EditText(a).apply {
            setText(WifiAddress.DEFAULT.toString())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        AlertDialog.Builder(a)
            .setTitle("Wi-Fi adapter")
            .setMessage("Join the adapter's Wi-Fi in the phone's settings first. Address (host:port):")
            .setView(field)
            .setPositiveButton("Connect") { _, _ ->
                val address = WifiAddress.parse(field.text.toString())
                if (address == null) info(a, "Wi-Fi adapter", "That isn't an address like 192.168.0.10:35000.")
                else ctl.connectWifi(address)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** USB cables plugged in, until the connect screen offers them (#54). */
    private fun usb(a: Activity) {
        val found = ctl.usbAdapters(a)
        if (found.isEmpty()) {
            info(a, "USB adapter", "No USB OBD adapter is plugged in. Plug the cable into the phone with a USB-OTG adapter.")
            return
        }
        AlertDialog.Builder(a)
            .setTitle("USB adapter")
            .setItems(found.map { it.name }.toTypedArray()) { _, i -> ctl.connectUsb(found[i].device) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The demo car talking like a pre-2008 car, to try how the app handles the older protocols (#50). */
    private fun legacyDemo(a: Activity) {
        val buses = DemoLink.Bus.entries.filter { !it.isCan }
        AlertDialog.Builder(a)
            .setTitle("Demo car (older, non-CAN)")
            .setItems(buses.map { it.label }.toTypedArray()) { _, i -> ctl.connectDemo(buses[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Saved cars until the UI has My cars (#52): list, save, choose, rename, delete. */
    private fun cars(a: Activity) {
        val cars = ctl.cars()
        val current = ctl.currentCar?.id
        val status = when {
            ctl.unsavedCarConnected -> "Connected car isn't saved" + (ctl.likelyCar?.let { " (maybe ${it.name})" } ?: "")
            current != null -> "Current: ${ctl.currentCar?.name}"
            else -> "No current car"
        }
        val items = cars.map { c ->
            (if (c.id == current) "✓ " else "") + c.name + (c.vin?.let { "\n$it" } ?: "\nno VIN") to { car(a, c) }
        } + listOf(
            "Save the connected car…" to { carName(a, "Save the connected car", ctl.connectedCarMake().orEmpty()) { d -> ctl.addCar(d, true) } },
            "Save a car (not connected)…" to { carName(a, "Save a car", "") { d -> ctl.addCar(d, false) } },
        )
        AlertDialog.Builder(a)
            .setTitle("Saved cars · $status")
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun car(a: Activity, c: Car) {
        val checks = ctl.checkHistory().count { it.carId == c.id }
        val items = listOf(
            (if (ctl.state == ObdController.State.CONNECTED) "This is the connected car" else "Make current") to { ctl.selectCar(c.id) },
            "Rename…" to { carName(a, "Rename", c.name) { d -> ctl.updateCar(c.id, d.copy(make = c.make, model = c.model, year = c.year, tankLitres = c.tankLitres)) } },
            "Power type (${c.powerType?.label ?: "not given"})…" to { carPower(a, c) },
            "Delete, keep its $checks checks" to { ctl.deleteCar(c.id, deleteChecks = false) },
            "Delete with its $checks checks" to { ctl.deleteCar(c.id, deleteChecks = true) },
        )
        AlertDialog.Builder(a)
            .setTitle(c.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    /** Set a saved car's power type until the UI asks for it (#70); "Not given" clears it. */
    private fun carPower(a: Activity, c: Car) {
        val choices = PowerType.entries.filter { it != PowerType.UNKNOWN }
        val labels = choices.map { it.label } + "Not given"
        AlertDialog.Builder(a)
            .setTitle("${c.name}: power type")
            .setItems(labels.toTypedArray()) { _, i ->
                val chosen = choices.getOrNull(i) ?: PowerType.UNKNOWN
                ctl.updateCar(c.id, CarDetails(c.name, c.make, c.model, c.year, c.tankLitres, chosen))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The power type the app goes by, where it came from, and what it hides. */
    private fun power(): String {
        val p = ctl.power
        val pack = ctl.batteryPackPercent?.let { "%.0f %%".format(Locale.US, it) } ?: "—"
        return listOf(
            "Power type: ${p.type.label}",
            "From: ${p.source.name.lowercase().replace('_', ' ')}",
            "The car says: ${p.reported?.label ?: "nothing (or offline)"}",
            "Saved car: ${p.saved?.label ?: "not given"}",
            if (p.savedDisagrees) "The saved car's choice differs from what the app goes by (${p.type.label})." else null,
            "Not applicable: ${p.notApplicable.joinToString { it.name.lowercase() }.ifEmpty { "none" }}",
            "Battery pack (5B): $pack",
        ).filterNotNull().joinToString("\n")
    }

    /** Ask for a name ([prefill]); [save] gets it as details. A refused name shows its reason. */
    private fun carName(a: Activity, title: String, prefill: String, save: (CarDetails) -> Unit) {
        val field = EditText(a).apply { setText(prefill); setSingleLine() }
        AlertDialog.Builder(a)
            .setTitle(title)
            .setMessage("Name:")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                try { save(CarDetails(field.text.toString())) } catch (e: IllegalArgumentException) { info(a, title, e.message.orEmpty()) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Pick metric / US / UK until the UI has a settings row (redraws the screen after). */
    private fun units(a: Activity) {
        val presets = Units.Preset.entries
        AlertDialog.Builder(a)
            .setTitle("Units")
            .setItems(presets.map { it.label }.toTypedArray()) { _, i ->
                ctl.units = presets[i].settings
                a.recreate() // simplest full redraw: the connection survives it (see CLAUDE.md)
            }
            .show()
    }

    private fun trip(): String {
        val t = ctl.trip
        fun hms(s: Double) = "%d:%02d:%02d".format((s / 3600).toInt(), (s / 60 % 60).toInt(), (s % 60).toInt())
        return buildString {
            appendLine("Duration      ${hms(t.durationS)}  (moving ${hms(t.movingS)}, idle ${hms(t.idleS)})")
            appendLine("Distance      ${Units.distance(t.distanceKm, decimals = 2).text}")
            appendLine("Avg speed     ${Units.speed(t.avgSpeedKmh, decimals = 1).text}   ·   max ${Units.speed(t.maxSpeedKmh).text}")
            appendLine("Max RPM       %.0f".format(t.maxRpm))
            appendLine("Fuel used     ${t.fuelUsedL?.let { Units.volume(it).text } ?: "not available"}")
            appendLine("Average       ${Units.economy(t.avgLPer100km).text}")
            appendLine("Right now     ${t.instantLPer100km?.let { Units.economy(it).text } ?: t.instantLPerHour?.let { Units.fuelRate(it).text + " (stopped)" } ?: "—"}")
            append("Fuel source   ${t.fuelSource ?: "none (car reports neither fuel rate nor air flow)"}")
        }
    }

    private fun recordings(a: Activity) {
        val files = ctl.recordings()
        if (files.isEmpty()) { info(a, "Recordings", "No recordings yet."); return }
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        AlertDialog.Builder(a)
            .setTitle("Tap a recording to share it")
            .setItems(files.map { "${it.name}\n${fmt.format(Date(it.lastModified()))} · ${it.length() / 1024} KB" }.toTypedArray()) { _, i ->
                ctl.shareIntent(files[i])?.let { a.startActivity(Intent.createChooser(it, "Share recording")) }
            }
            .show()
    }
}
