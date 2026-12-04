package com.obdreader.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Records a drive to CSV files in the app's "recordings" folder:
 *
 *  - drive_YYYYMMDD_HHMMSS.csv        one row per second: time, every live value, trip figures
 *  - drive_YYYYMMDD_HHMMSS_events.csv connection events, fault codes found/cleared, test results
 *
 * Rows use the latest known value of each PID (values are polled in rotation, so a cell
 * can repeat until the next reading). Empty cell = no reading yet.
 */
object Recorder {
    private val io = Executors.newSingleThreadScheduledExecutor()
    private var task: ScheduledFuture<*>? = null
    private var data: FileWriter? = null
    private var events: FileWriter? = null
    private var columns: List<Pid> = emptyList()
    private var startMs = 0L

    @Volatile var current: File? = null
        private set
    val isRecording get() = current != null

    private val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)

    fun dir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "recordings").apply { mkdirs() }

    /** Start recording the given live values. Returns the data file. */
    @Synchronized
    fun start(ctx: Context, pids: List<Pid>): File {
        stop()
        val name = "drive_" + stamp.format(Date())
        val file = File(dir(ctx), "$name.csv")
        columns = pids
        startMs = System.currentTimeMillis()
        data = FileWriter(file).apply {
            write(csv(listOf("time", "elapsed_s") + pids.map { "${it.label} (${it.unit})".trim() } +
                listOf("trip_km", "fuel_used_l", "fuel_rate_lph", "consumption_l_100km")))
        }
        events = FileWriter(File(dir(ctx), "${name}_events.csv")).apply { write(csv(listOf("time", "event", "detail"))) }
        current = file
        task = io.scheduleWithFixedDelay({ writeRow() }, 1, 1, TimeUnit.SECONDS)
        event("recording started", "${pids.size} values")
        return file
    }

    @Synchronized
    fun stop() {
        if (current == null) return
        event("recording stopped", "")
        task?.cancel(false); task = null
        val d = data; val e = events
        data = null; events = null; current = null
        io.execute { try { d?.close(); e?.close() } catch (_: Exception) { } }
    }

    /** Add a line to the events file (no-op when not recording). Safe from any thread. */
    fun event(kind: String, detail: String) {
        val now = Date()
        val w = events ?: return // capture now: stop() clears the field before the write runs
        io.execute {
            try { w.write(csv(listOf(iso.format(now), kind, detail))); w.flush() } catch (_: Exception) { }
        }
    }

    private fun writeRow() {
        val w = data ?: return
        try {
            val now = System.currentTimeMillis()
            val trip = Trip.snapshot()
            val cells = mutableListOf(iso.format(Date(now)), "%.1f".format(Locale.US, (now - startMs) / 1000.0))
            for (p in columns) cells += History.latest(p.pid, 10_000)?.let { "%.${p.decimals}f".format(Locale.US, it) } ?: ""
            cells += "%.3f".format(Locale.US, trip.distanceKm)
            cells += trip.fuelUsedL?.let { "%.3f".format(Locale.US, it) } ?: ""
            cells += trip.instantLPerHour?.let { "%.2f".format(Locale.US, it) } ?: ""
            cells += trip.instantLPer100km?.let { "%.1f".format(Locale.US, it) } ?: ""
            w.write(csv(cells))
            w.flush()
        } catch (_: Exception) { }
    }

    private fun csv(cells: List<String>) =
        cells.joinToString(",") { c -> if (c.any { it == ',' || it == '"' || it == '\n' }) "\"" + c.replace("\"", "\"\"") + "\"" else c } + "\n"

    /** Saved recordings, newest first (data files only; each has a matching _events file). */
    fun files(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.endsWith(".csv") && !f.name.endsWith("_events.csv") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun eventsFileFor(file: File) = File(file.parentFile, file.name.removeSuffix(".csv") + "_events.csv")

    /** Deletes a recording and its events file. */
    fun delete(file: File) {
        if (file == current) stop()
        file.delete(); eventsFileFor(file).delete()
    }

    /** A share Intent for a recording (data + events). Use with Intent.createChooser. */
    fun shareIntent(ctx: Context, file: File): Intent {
        val uris = arrayListOf(RecordingsProvider.uriFor(ctx, file))
        val ev = eventsFileFor(file)
        if (ev.exists()) uris += RecordingsProvider.uriFor(ctx, ev)
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/csv"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "OBD recording ${file.nameWithoutExtension}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/**
 * Read-only access to shared files for other apps (share sheet), without AndroidX FileProvider.
 * content://<package>.recordings/<file name>          a recording
 * content://<package>.recordings/exports/<file name> a check-history export
 * content://<package>.recordings/probes/<file name>  an extra-data probe report
 */
class RecordingsProvider : ContentProvider() {

    companion object {
        private const val EXPORTS = "exports"
        private const val PROBES = "probes"
        fun authority(ctx: Context) = ctx.packageName + ".recordings"
        fun uriFor(ctx: Context, file: File): Uri = Uri.parse("content://${authority(ctx)}/${Uri.encode(file.name)}")
        fun exportUriFor(ctx: Context, file: File): Uri =
            Uri.parse("content://${authority(ctx)}/$EXPORTS/${Uri.encode(file.name)}")
        /** Where history exports are written before sharing (cache: the system may clear it, which is fine). */
        fun exportsDir(ctx: Context): File = File(ctx.cacheDir, EXPORTS).apply { mkdirs() }
        /** Extra-data probe reports: kept (not cache), since the owner runs it twice and shares both. */
        fun probesDir(ctx: Context): File = File(ctx.filesDir, PROBES).apply { mkdirs() }
        fun probeUriFor(ctx: Context, file: File): Uri =
            Uri.parse("content://${authority(ctx)}/$PROBES/${Uri.encode(file.name)}")
    }

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val segments = uri.pathSegments
        val (dir, name) = when {
            segments.size == 1 -> Recorder.dir(ctx) to segments[0]
            segments.size == 2 && segments[0] == EXPORTS -> exportsDir(ctx) to segments[1]
            segments.size == 2 && segments[0] == PROBES -> probesDir(ctx) to segments[1]
            else -> return null
        }
        if (name.contains('/') || name.contains("..")) return null
        val f = File(dir, name)
        return f.takeIf { it.isFile }
    }

    override fun onCreate() = true

    override fun getType(uri: Uri) = when (uri.lastPathSegment?.substringAfterLast('.')) {
        "json" -> "application/json"
        "txt" -> "text/plain"
        else -> "text/csv"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = fileFor(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { c -> when (c) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
