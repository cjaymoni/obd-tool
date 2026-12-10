// Checks the plain titles for fault codes (maker-codes/plain-titles.tsv, read by PlainTitles.kt).
// Run with tools/plain_check/run.sh. To add titles for new descriptions, add lines to the file
// (mechanic's description<TAB>plain title); see the style notes in maker-codes/README.md.

import com.obdreader.app.DtcDescriptions
import com.obdreader.app.MakerCodeList
import com.obdreader.app.PlainTitles
import java.io.File

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("PASS  $name") else { println("FAIL  $name"); failures++ }
}

/** Words a driver can't use; a plain title shouldn't need them. */
private val JARGON = Regex("""\b(circuit|bank [12]|range/performance|malfunction|PCM|ECM|ECU|TCM|HO2S|O2|solenoid|EVAP|MAF)\b""",
    RegexOption.IGNORE_CASE)

fun main() {
    val titles = PlainTitles.all
    check("plain titles load (${titles.size})", titles.size > 1000)

    val dir = File(System.getenv("MAKER_CODES_DIR") ?: "maker-codes")
    val listTexts = dir.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().flatMap { f ->
        MakerCodeList.parse(f.nameWithoutExtension, f.readText(), "2000-01-01").rows.map { it.text }
    }
    val needed = (DtcDescriptions.GENERIC.values + DtcDescriptions.manufacturerTables.values.flatMap { it.values } + listTexts).toSet()
    val missing = needed.filter { it !in titles }
    check("every description has a plain title (${needed.size} descriptions" +
        if (missing.isEmpty()) ")" else ", ${missing.size} missing, e.g. ${missing.take(3)})", missing.isEmpty())

    check("no blank or overlong title (65 characters at most)", titles.values.all { it.isNotBlank() && it.length <= 65 })
    val jargon = titles.values.filter { JARGON.containsMatchIn(it) }
    check("no mechanic jargon in titles" + if (jargon.isEmpty()) "" else " (${jargon.take(3)})", jargon.isEmpty())
    check("no full stop at the end", titles.values.none { it.endsWith(".") })

    check("P0302 reads plainly", PlainTitles.of(DtcDescriptions.describe("P0302")) != DtcDescriptions.describe("P0302"))
    check("a description with no title is shown as it is", PlainTitles.of("Not in the file") == "Not in the file")
    val unused = titles.keys.count { it !in needed }
    println("      (${titles.size} titles, $unused for descriptions the app no longer gives)")

    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}
