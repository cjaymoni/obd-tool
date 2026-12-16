package com.obdreader.app

import java.io.IOException
import java.io.InputStream

/**
 * The serial line a Bluetooth LE ELM327 adapter offers: there's no standard, so each family uses its
 * own GATT service with one characteristic to write commands to and one that notifies replies.
 *
 * Pure (no Android), so the rules can be checked on a computer; [BleElm327Connection] uses them.
 */
object BleUart {

    /** One GATT characteristic as the adapter describes it. UUIDs in any case, short or full form. */
    data class Characteristic(
        val uuid: String,
        val canNotify: Boolean,
        val canIndicate: Boolean,
        val canWrite: Boolean,
        val canWriteNoResponse: Boolean,
    )

    data class Service(val uuid: String, val characteristics: List<Characteristic>)

    /** Where to send commands and where replies come from, in full lowercase UUIDs. */
    data class Line(
        val service: String,
        val notify: String,
        val write: String,
        /** The command characteristic takes writes without a confirmation (faster for one-packet commands). */
        val writeNoResponse: Boolean,
        /** It takes confirmed writes, used when a command needs several packets (a cheap adapter's buffer is small). */
        val writeWithResponse: Boolean,
        /** The reply characteristic indicates rather than notifies. */
        val indicate: Boolean,
    )

    /** A known adapter family: its service, and its reply and command characteristics. */
    private data class Known(val service: String, val notify: String, val write: String)

    /** Known families first, so an adapter that also has other services picks the right one. */
    private val KNOWN = listOf(
        // most cheap BLE adapters (Vgate iCar Pro BLE, Veepeak BLE, many "OBDII" clones)
        Known(full("fff0"), full("fff1"), full("fff2")),
        // HM-10 style modules: one characteristic both ways
        Known(full("ffe0"), full("ffe1"), full("ffe1")),
        // Vgate vLinker BLE: one characteristic both ways
        Known("e7810a71-73ae-499d-8c15-faa9aef0c3f2", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"),
        // Nordic UART Service
        Known("6e400001-b5a3-f393-e0a9-e50e24dcca9e", "6e400003-b5a3-f393-e0a9-e50e24dcca9e", "6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
    )

    /** Standard services no adapter uses for its serial line (generic access/attribute, device info, battery). */
    private val STANDARD = setOf("1800", "1801", "180a", "180f").map(::full).toSet()

    /**
     * The serial line among [services], or null if there's none (not an ELM327 adapter). A known
     * family wins; otherwise the first other service with a characteristic that notifies (or
     * indicates) and one that can be written (the same one is fine).
     */
    fun pick(services: List<Service>): Line? {
        val byUuid = services.associateBy { full(it.uuid) }
        for (k in KNOWN) {
            val s = byUuid[k.service] ?: continue
            val notify = s.characteristics.firstOrNull { full(it.uuid) == k.notify && (it.canNotify || it.canIndicate) } ?: continue
            val write = s.characteristics.firstOrNull { full(it.uuid) == k.write && (it.canWrite || it.canWriteNoResponse) } ?: continue
            return line(k.service, notify, write)
        }
        for (s in services) {
            if (full(s.uuid) in STANDARD) continue
            val notify = s.characteristics.firstOrNull { it.canNotify || it.canIndicate } ?: continue
            // prefer a separate write characteristic: on two-characteristic adapters the notify one is read-only
            val write = s.characteristics.firstOrNull { it !== notify && (it.canWrite || it.canWriteNoResponse) }
                ?: notify.takeIf { it.canWrite || it.canWriteNoResponse } ?: continue
            return line(full(s.uuid), notify, write)
        }
        return null
    }

    private fun line(service: String, notify: Characteristic, write: Characteristic) = Line(
        service = service,
        notify = full(notify.uuid),
        write = full(write.uuid),
        writeNoResponse = write.canWriteNoResponse,
        writeWithResponse = write.canWrite,
        indicate = !notify.canNotify && notify.canIndicate,
    )

    /** A UUID in full lowercase form; a 16-bit one ("FFF0") gets the Bluetooth base UUID. */
    fun full(uuid: String): String {
        val u = uuid.trim().lowercase()
        return if (u.length == SHORT_UUID_LENGTH) "0000$u-0000-1000-8000-00805f9b34fb" else u
    }

    /**
     * [bytes] split into packets of at most [maxLength] bytes: what fits in one BLE write. Commands
     * are a few bytes, but a laptop on the bridge can send longer lines.
     */
    fun packets(bytes: ByteArray, maxLength: Int): List<ByteArray> {
        require(maxLength > 0) { "maxLength must be positive, was $maxLength" }
        return (bytes.indices step maxLength).map { bytes.copyOfRange(it, minOf(it + maxLength, bytes.size)) }
    }

    /** Bytes in one write: the ATT MTU less its 3-byte header. The default MTU is 23, so 20. */
    fun payloadFor(mtu: Int): Int = (mtu - ATT_HEADER).coerceAtLeast(DEFAULT_MTU - ATT_HEADER)

    /** How a BLE adapter is stored (remembered adapter, VIN strikes): "ble://AA:BB:CC:DD:EE:FF". */
    fun keyFor(address: String): String = KEY_PREFIX + address.uppercase()

    /** The Bluetooth address in a stored [key], or null if it isn't a valid BLE key. */
    fun addressFromKey(key: String?): String? =
        key?.takeIf { it.startsWith(KEY_PREFIX) }?.removePrefix(KEY_PREFIX)?.uppercase()?.takeIf { MAC.matches(it) }

    /** What a BLE adapter is called in the app: "IOS-Vlink (Bluetooth LE)". */
    fun displayName(name: String?): String = "${name?.takeIf { it.isNotBlank() } ?: "Adapter"}$BLE_SUFFIX"

    /** The plain name in a [displayName], e.g. a remembered one, or null if there's none. */
    fun nameFromDisplay(display: String?): String? =
        display?.takeIf { it != displayName(null) } // the placeholder isn't a name: let Android's win
            ?.removeSuffix(BLE_SUFFIX)?.takeIf { it.isNotBlank() && it != display }

    private const val BLE_SUFFIX = " (Bluetooth LE)"

    /** Adapter names worth listing first ("OBDII", "IOS-Vlink", "Veepeak"…); others may still be adapters. */
    fun looksLikeObd(name: String?): Boolean {
        val n = name.orEmpty().uppercase()
        return OBD_NAMES.any { it in n }
    }

    /**
     * Whether another scan may start now, given when the recent ones started (on a clock that doesn't
     * jump, e.g. elapsedRealtime). Changes [recentStartsMs]: drops the starts that no longer count. Android allows 5 starts
     * in 30 s and silently returns nothing for more, so the app refuses instead of showing an empty list.
     */
    fun admitScan(recentStartsMs: MutableList<Long>, nowMs: Long): Boolean {
        recentStartsMs.removeAll { nowMs - it !in 0 until SCAN_WINDOW_MS } // old ones no longer count
        return recentStartsMs.size < SCANS_PER_WINDOW
    }

    /** A plain sentence for a GATT status from a failed connection (the number goes to the log). */
    fun connectProblem(status: Int): String = when (status) {
        STATUS_TIMEOUT, STATUS_GATT_ERROR, STATUS_FAILED_TO_ESTABLISH ->
            "Couldn't reach the Bluetooth LE adapter. Is it plugged in, with the ignition on, and not connected to another phone?"
        STATUS_REMOTE_ENDED -> "The Bluetooth LE adapter ended the connection. Unplug it for a few seconds and try again."
        // the status number is in the log (the caller logs the failed operation with it), not in the sentence
        else -> "The Bluetooth LE connection failed. Try again, or turn Bluetooth off and on."
    }

    /** Whether a failed BLE set-up gets another try: after Android's catch-all error 133, once. */
    fun retryAfter(status: Int?, attempt: Int, attempts: Int): Boolean = status == STATUS_GATT_ERROR && attempt < attempts

    /**
     * What to tell the user when BLE set-up failed: the connection itself (failed, timed out, dropped)
     * by its status, otherwise that the adapter didn't take the set-up. Numbers go to the log only.
     */
    fun setupProblem(connecting: Boolean, dropped: Boolean, status: Int?): String = when {
        dropped && status == null -> "The Bluetooth LE adapter disconnected. Unplug it for a few seconds and try again."
        connecting || dropped -> connectProblem(status ?: STATUS_TIMEOUT)
        else -> "The Bluetooth LE adapter didn't accept the connection set-up. Turn Bluetooth off and on, then try again."
    }

    /** Android's catch-all GATT error: often gone on a second try. */
    const val STATUS_GATT_ERROR = 133
    const val STATUS_TIMEOUT = 8
    private const val STATUS_REMOTE_ENDED = 19
    private const val STATUS_FAILED_TO_ESTABLISH = 62
    const val SCAN_WINDOW_MS = 30_000L
    private const val SCANS_PER_WINDOW = 5
    private const val KEY_PREFIX = "ble://"
    private val MAC = Regex("[0-9A-F]{2}(:[0-9A-F]{2}){5}")
    private val OBD_NAMES = listOf("OBD", "ELM", "VLINK", "V-LINK", "VEEPEAK", "VGATE", "ICAR", "KONNWEI", "CARISTA")
    private const val SHORT_UUID_LENGTH = 4
    private const val ATT_HEADER = 3
    const val DEFAULT_MTU = 23
}

/**
 * An [InputStream] fed from another thread (BLE notifications arrive on a binder thread), read the
 * way [Elm327Link] reads a socket: [available], then [read]. After [close] (the adapter went away),
 * what's left can still be read; then [available] throws, like a closed socket, so the
 * connection is reported lost instead of every request timing out.
 */
class ByteQueueInputStream : InputStream() {
    private val lock = Object()
    private val queue = ArrayDeque<Byte>()
    private var closed = false

    /** Add bytes that arrived. Ignored after [close]. */
    fun offer(bytes: ByteArray) = synchronized(lock) {
        if (closed) return
        for (b in bytes) queue.addLast(b)
        lock.notifyAll()
    }

    override fun available(): Int = synchronized(lock) {
        if (queue.isEmpty() && closed) throw IOException("Connection closed")
        queue.size
    }

    /** The next byte, waiting for one if needed; -1 once closed and empty. */
    override fun read(): Int = synchronized(lock) {
        while (queue.isEmpty() && !closed) lock.wait()
        if (queue.isEmpty()) -1 else queue.removeFirst().toInt() and BYTE_MASK
    }

    override fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    private companion object {
        const val BYTE_MASK = 0xFF
    }
}

/**
 * The one-at-a-time GATT operations of a BLE connection, without Android, so the waiting rules can be
 * checked on a computer. The connection thread [run]s a step: it starts the operation and waits; the
 * GATT callback (on another thread) [finish]es it. A callback only finishes the step it belongs to
 * (same [Op], same characteristic or descriptor), so a late or unasked one (Android 14 changes the
 * MTU by itself) can't end another step early. [failAll] (disconnect, close) wakes any step.
 */
class GattSteps {
    enum class Op { CONNECT, MTU, DISCOVER, DESCRIPTOR, WRITE }

    /** No answer in time: GATT may still be busy with it, so the connection can't go on. */
    class Timeout(what: String) : IOException("Bluetooth LE: no answer to $what")

    /** The operation ended badly; [status] is the GATT status, if there was one. */
    open class Failed(what: String, val op: Op, val status: Int?, detail: String) :
        IOException("Bluetooth LE: $what failed${if (detail.isEmpty()) "" else " ($detail)"}")

    /** The connection dropped (while waiting, or earlier in this attempt): not the adapter refusing. */
    class Disconnected(what: String, op: Op, status: Int?) :
        Failed(what, op, status, "disconnected${status?.let { ", status $it" } ?: ""}")

    private class Pending(val op: Op, val key: String?) {
        val done = java.util.concurrent.CountDownLatch(1)
        @Volatile var ok = false
        @Volatile var status: Int? = null
        @Volatile var detail = ""
        @Volatile var dropped = false
    }

    private val lock = Any()
    private var pending: Pending? = null
    /** The connection attempt callbacks may speak for ([newAttempt]); older ones are ignored. */
    private var attempt = 0
    /** This attempt's connection dropped (sticky: a drop between steps fails the next one). */
    private var droppedStatus: Int? = null
    private var dropped = false
    @Volatile var aborted = false
        private set

    /** A new connection attempt [n]: forget the last one's drop; its late callbacks are ignored from now. */
    fun newAttempt(n: Int) {
        synchronized(lock) {
            attempt = n
            dropped = false
            droppedStatus = null
        }
    }

    /**
     * Start [op] with [begin] (false = Android refused to start it) and wait up to [timeoutMs] for its
     * callback. [key] = the characteristic or descriptor it's for, if any.
     * @throws IOException "Connection cancelled" after [abort], [Timeout], [Disconnected] or [Failed].
     */
    fun run(op: Op, what: String, timeoutMs: Long, key: String? = null, begin: () -> Boolean) {
        val p = Pending(op, key)
        synchronized(lock) {
            pending = p
            // after setting pending: an abort() or a drop from now on wakes this step
            if (aborted) { pending = null; throw IOException(CANCELLED) }
            if (dropped) { pending = null; throw Disconnected(what, op, droppedStatus) }
        }
        try {
            if (!begin()) throw Failed(what, op, null, "couldn't start")
            val answered = try {
                p.done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt() // keep the flag for whoever is stopping this thread
                throw IOException(CANCELLED, e)
            }
            if (aborted) throw IOException(CANCELLED)
            if (p.dropped) throw Disconnected(what, op, p.status)
            if (!answered) throw Timeout(what)
            if (!p.ok) throw Failed(what, op, p.status, p.detail)
        } finally {
            synchronized(lock) { if (pending === p) pending = null }
        }
    }

    /**
     * The callback for [op] (on [key], if any) of connection attempt [from] arrived. Ignored unless it's
     * the step being waited for, in the current attempt.
     */
    fun finish(op: Op, ok: Boolean, status: Int? = null, key: String? = null, detail: String = "", from: Int = attempt) {
        synchronized(lock) {
            if (from != attempt) return
            val p = pending ?: return
            if (p.op != op || !p.key.equals(key, ignoreCase = true)) return // null only matches null
            p.ok = ok; p.status = status; p.detail = detail
            p.done.countDown()
        }
    }

    /** Attempt [from]'s connection dropped: the waiting step fails, and so does every later one in it. */
    fun disconnected(status: Int?, from: Int = attempt) {
        synchronized(lock) {
            if (from != attempt) return
            dropped = true
            droppedStatus = status
            pending?.let { it.dropped = true; it.status = status; it.done.countDown() }
        }
    }

    /** Closed: whatever step is waiting fails. */
    fun failAll(status: Int?, detail: String) = synchronized(lock) {
        pending?.let { it.ok = false; it.status = status; it.detail = detail; it.done.countDown() }
    }

    /** Cancel: the waiting step and every later one end with "Connection cancelled". */
    fun abort() {
        aborted = true
        failAll(null, "cancelled")
    }

    companion object {
        const val CANCELLED = "Connection cancelled"
    }
}
