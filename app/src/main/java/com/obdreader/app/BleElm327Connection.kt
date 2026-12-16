package com.obdreader.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.obdreader.app.GattSteps.Op
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * An ELM327 adapter over Bluetooth LE (GATT). The adapter's serial line is a pair of characteristics
 * ([BleUart.pick]): commands are written to one, replies arrive as notifications on the other and are
 * queued in a [ByteQueueInputStream]. The conversation itself is in [Elm327Link].
 *
 * GATT allows one operation at a time and answers on a binder thread; [GattSteps] starts each one and
 * waits for its own callback. One instance per connection attempt: [connect] once, then [close].
 * All methods block, so call them from a background thread only. Needs BLUETOOTH_CONNECT on
 * Android 12+ (the controller checks it).
 */
@SuppressLint("MissingPermission") // the controller checks the Bluetooth permission before connecting
class BleElm327Connection(private val ctx: Context, log: (String) -> Unit) : Elm327Link(log) {

    private val steps = GattSteps()
    /** Replies; ended (for good) once a connection that was in use drops or closes. */
    private val input = ByteQueueInputStream()
    private val gatt = AtomicReference<BluetoothGatt?>(null)
    @Volatile private var connected = false
    @Volatile private var used = false
    /** Set-up is done and the adapter is in use: from now on a drop ends the reply stream. */
    @Volatile private var started = false
    /** Which connection attempt callbacks may speak for; an older attempt's late ones are ignored. */
    @Volatile private var attempt = 0
    @Volatile private var line: BleUart.Line? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null
    @Volatile private var mtu = BleUart.DEFAULT_MTU

    override val isConnected: Boolean get() = connected

    @Throws(IOException::class)
    fun connect(device: BluetoothDevice) {
        check(!used) { "A BleElm327Connection connects once; make a new one" }
        used = true
        try {
            setUpWithRetry(device)
        } catch (e: Exception) {
            // anything (a SecurityException too): let go of the GATT client, or the adapter stays taken
            close()
            throw when {
                steps.aborted -> IOException(GattSteps.CANCELLED)
                e is ConnectFailedException -> e
                else -> {
                    // a step that timed out, or an error Android gave: the detail is for the log
                    log("BLE: set-up failed: ${e.message ?: e.javaClass.simpleName}")
                    val reason = if (e is IOException) BleUart.setupProblem(connecting = false, dropped = false, status = null)
                    else ConnectFailure.UNKNOWN
                    ConnectFailedException(reason, e)
                }
            }
        }
        started = true
        try {
            start(input, BleOutput())
        } catch (e: IOException) {
            throw if (steps.aborted) IOException(GattSteps.CANCELLED) else e
        }
    }

    /**
     * A drop before the adapter answered anything says so as Bluetooth LE words it; once it has answered (or the
     * car has), the step it got to says more, as for every adapter.
     */
    override fun setupFailed(e: IOException): ConnectFailedException {
        if (e !is GattSteps.Disconnected || adapterAnswered) return super.setupFailed(e)
        log("BLE: ${e.message}")
        return ConnectFailedException(BleUart.setupProblem(connecting = false, dropped = true, status = e.status), e)
    }

    /**
     * Set the adapter up, once more after Android's catch-all error 133 (a connection that fails, or
     * comes up and drops at once), which a second attempt often clears. A failure says what to check
     * in plain words; the status number goes to the log.
     */
    private fun setUpWithRetry(device: BluetoothDevice) {
        for (n in 1..CONNECT_ATTEMPTS) {
            try {
                setUp(device, n)
                return
            } catch (e: GattSteps.Failed) {
                log("BLE: ${e.message}")
                closeGatt()
                connected = false
                if (BleUart.retryAfter(e.status, n, CONNECT_ATTEMPTS)) {
                    pause(RETRY_PAUSE_MS)
                    continue
                }
                val connecting = e.op == Op.CONNECT
                throw ConnectFailedException(BleUart.setupProblem(connecting, dropped = e is GattSteps.Disconnected, status = e.status), e)
            }
        }
    }

    private fun setUp(device: BluetoothDevice, n: Int) {
        attempt = n
        steps.newAttempt(n) // the last attempt's drop and late callbacks no longer count
        mtu = BleUart.DEFAULT_MTU
        line = null
        writeChar = null
        val cb = AttemptCallback(n)
        try {
            steps.run(Op.CONNECT, "connect", CONNECT_TIMEOUT_MS) {
                val g = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
                    ?: throw ConnectFailedException("Bluetooth LE isn't available right now. Turn Bluetooth off and on.")
                gatt.set(g)
                true
            }
        } catch (e: GattSteps.Timeout) {
            throw ConnectFailedException(BleUart.connectProblem(BleUart.STATUS_TIMEOUT), e)
        }
        val g = gatt.get() ?: throw IOException(GattSteps.CANCELLED)
        // a bigger MTU fits a whole reply line in one notification; an adapter that refuses (or doesn't
        // answer: discovery doesn't need the MTU step to be over) keeps 23. A drop isn't a refusal.
        try {
            steps.run(Op.MTU, "MTU", OP_TIMEOUT_MS) { g.requestMtu(REQUESTED_MTU) }
        } catch (e: GattSteps.Disconnected) {
            throw e
        } catch (e: GattSteps.Failed) {
            log("BLE: MTU stays $mtu (${e.message})")
        } catch (e: GattSteps.Timeout) {
            log("BLE: MTU stays $mtu (${e.message})")
        }
        steps.run(Op.DISCOVER, "service discovery", DISCOVERY_TIMEOUT_MS) { g.discoverServices() }
        val l = BleUart.pick(g.services.map(::describe)) ?: run {
            log("BLE: no serial service among ${g.services.size} service(s)")
            throw ConnectFailedException("This Bluetooth LE device isn't an OBD adapter.")
        }
        log("BLE: service ${l.service}, replies ${l.notify}, commands ${l.write}")
        val service = g.getService(UUID.fromString(l.service)) ?: throw IOException("Bluetooth LE: the adapter's service went away")
        val notify = service.getCharacteristic(UUID.fromString(l.notify)) ?: throw IOException("Bluetooth LE: no reply characteristic")
        writeChar = service.getCharacteristic(UUID.fromString(l.write)) ?: throw IOException("Bluetooth LE: no command characteristic")
        line = l
        enableReplies(g, notify, l.indicate)
    }

    private fun pause(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException(GattSteps.CANCELLED, e)
        }
    }

    private fun enableReplies(g: BluetoothGatt, notify: BluetoothGattCharacteristic, indicate: Boolean) {
        if (!g.setCharacteristicNotification(notify, true)) throw ConnectFailedException(BleUart.setupProblem(connecting = false, dropped = false, status = null))
        // the switch on the adapter's side; a few adapters send replies without one
        val cccd = notify.getDescriptor(CCCD) ?: return
        val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        steps.run(Op.DESCRIPTOR, "turning on replies", OP_TIMEOUT_MS, key = notify.uuid.toString()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { cccd.value = value; g.writeDescriptor(cccd) }
        }
    }

    private fun describe(s: android.bluetooth.BluetoothGattService) = BleUart.Service(
        s.uuid.toString(),
        s.characteristics.map { c ->
            val p = c.properties
            BleUart.Characteristic(
                uuid = c.uuid.toString(),
                canNotify = p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0,
                canIndicate = p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0,
                canWrite = p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0,
                canWriteNoResponse = p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0,
            )
        },
    )

    /**
     * The callbacks of connection attempt [n]. [GattSteps] ignores an earlier attempt's late ones under
     * its own lock; [current] keeps them from touching this connection's state and replies too.
     */
    private inner class AttemptCallback(private val n: Int) : BluetoothGattCallback() {
        private val current: Boolean get() = n == attempt

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!current) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (steps.aborted) return // cancelled meanwhile: connect() closes it
                connected = true
                steps.finish(Op.CONNECT, ok = true, from = n)
                return
            }
            // disconnected (or a failed connect): wake whoever waits. Once in use the connection is
            // over, so end the reply stream; during set-up it stays open for the retry.
            connected = false
            if (started) input.close()
            steps.disconnected(status, from = n)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!current) return
            // also arrives unasked (Android 14 sets the MTU by itself): only finishes an MTU step
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleElm327Connection.mtu = mtu
            steps.finish(Op.MTU, status == BluetoothGatt.GATT_SUCCESS, status, detail = "status $status", from = n)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!current) return
            steps.finish(Op.DISCOVER, status == BluetoothGatt.GATT_SUCCESS, status, detail = "status $status", from = n)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (!current) return
            steps.finish(Op.DESCRIPTOR, status == BluetoothGatt.GATT_SUCCESS, status, d.characteristic.uuid.toString(), "status $status", from = n)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (!current) return
            steps.finish(Op.WRITE, status == BluetoothGatt.GATT_SUCCESS, status, c.uuid.toString(), "status $status", from = n)
        }

        // Android 13+ calls this one only (it's overridden without calling super, so never both)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (current) input.offer(value)
        }

        /**
         * Android 12 and older. On adapters with one characteristic both ways, a reply arriving while
         * a command is being written could read the command's bytes from the shared value; the ELM327
         * only answers after a whole command, so in practice nothing arrives then.
         */
        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (current) @Suppress("DEPRECATION") c.value?.let { input.offer(it.copyOf()) }
        }
    }

    /** Commands: collected until flush(), then written in packets that fit the MTU, one at a time. */
    private inner class BleOutput : OutputStream() {
        private val buffer = ByteArrayOutputStream()

        override fun write(b: Int) = buffer.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = buffer.write(b, off, len)

        override fun flush() {
            val bytes = buffer.toByteArray()
            buffer.reset()
            val g = gatt.get() ?: throw IOException("Not connected")
            val c = writeChar ?: throw IOException("Not connected")
            val l = line ?: throw IOException("Not connected")
            val packets = BleUart.packets(bytes, BleUart.payloadFor(mtu))
            // one packet: as fast as possible; several: wait for each, so a small adapter buffer keeps up
            val type = if (l.writeNoResponse && (packets.size == 1 || !l.writeWithResponse))
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            for (packet in packets) {
                steps.run(Op.WRITE, "sending a command", OP_TIMEOUT_MS, key = c.uuid.toString()) { writePacket(g, c, packet, type) }
            }
        }
    }

    private fun writePacket(g: BluetoothGatt, c: BluetoothGattCharacteristic, packet: ByteArray, type: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) g.writeCharacteristic(c, packet, type) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") run { c.writeType = type; c.value = packet; g.writeCharacteristic(c) }

    /**
     * Cancel from another thread: a connect in progress fails at once with an IOException, and a
     * connection that is already open is closed. An aborted instance can't be reused.
     */
    fun abort() {
        steps.abort()
        closeTransport()
    }

    override fun closeTransport() {
        connected = false
        input.close()
        steps.failAll(null, "closed")
        closeGatt()
    }

    private fun closeGatt() {
        val g = gatt.getAndSet(null) ?: return // exactly once, whichever thread gets here first
        g.disconnect()
        g.close() // no callbacks after this, so whoever waits was woken above
    }

    private companion object {
        /** The descriptor that turns notifications on (Client Characteristic Configuration). */
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        /** BLE has no connect timeout of its own (Android gives up after about 30 s). */
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val DISCOVERY_TIMEOUT_MS = 10_000L
        const val OP_TIMEOUT_MS = 3_000L
        /** Most adapters accept this; Android caps what it really uses. */
        const val REQUESTED_MTU = 247
        /** A second try after error 133 (connect failed, or dropped during set-up), a moment later. */
        const val CONNECT_ATTEMPTS = 2
        const val RETRY_PAUSE_MS = 500L
    }
}
