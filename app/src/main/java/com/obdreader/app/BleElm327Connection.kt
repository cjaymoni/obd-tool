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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An ELM327 adapter over Bluetooth LE (GATT). The adapter's serial line is a pair of characteristics
 * ([BleUart.pick]): commands are written to one, replies arrive as notifications on the other and are
 * queued in a [ByteQueueInputStream]. The conversation itself is in [Elm327Link].
 *
 * GATT allows one operation at a time and answers on a binder thread: each step here starts one
 * operation and waits for its callback. All methods block, so call them from a background thread only.
 * Needs BLUETOOTH_CONNECT on Android 12+ (the caller checks it).
 */
@SuppressLint("MissingPermission") // the controller checks the Bluetooth permission before connecting
class BleElm327Connection(private val ctx: Context, log: (String) -> Unit) : Elm327Link(log) {

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var aborted = false
    @Volatile private var connected = false
    /** The GATT operation being waited for: its callback (or a disconnect) opens [Pending.done]. */
    @Volatile private var pending: Pending? = null
    private val input = ByteQueueInputStream()
    private var writeChar: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    @Volatile private var mtu = BleUart.DEFAULT_MTU

    private class Pending(val what: String) {
        val done = CountDownLatch(1)
        @Volatile var ok = false
        @Volatile var detail = ""
        fun finish(ok: Boolean, detail: String = "") { this.ok = ok; this.detail = detail; done.countDown() }
    }

    override val isConnected: Boolean get() = connected

    @Throws(IOException::class)
    fun connect(device: BluetoothDevice) {
        close()
        try {
            val g = step("connect", CONNECT_TIMEOUT_MS) {
                device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
                true
            }.let { gatt ?: throw IOException("Connection cancelled") }
            // a bigger MTU fits a whole reply line in one notification; adapters that refuse keep 23
            if (!stepOptional("MTU", OP_TIMEOUT_MS) { g.requestMtu(REQUESTED_MTU) }) log("BLE: MTU stays $mtu")
            step("service discovery", DISCOVERY_TIMEOUT_MS) { g.discoverServices() }
            val line = BleUart.pick(g.services.map(::describe))
                ?: throw IOException("This Bluetooth LE device isn't an OBD adapter (no serial service found).")
            log("BLE: service ${line.service}, replies ${line.notify}, commands ${line.write}")
            val service = g.getService(UUID.fromString(line.service))
            val notify = service.getCharacteristic(UUID.fromString(line.notify))
            writeChar = service.getCharacteristic(UUID.fromString(line.write))
            writeType = if (line.writeNoResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            enableReplies(g, notify, line.indicate)
            if (aborted) throw IOException("Connection cancelled")
        } catch (e: IOException) {
            close()
            throw if (aborted) IOException("Connection cancelled") else e
        }
        try {
            start(input, BleOutput())
        } catch (e: IOException) {
            throw if (aborted) IOException("Connection cancelled") else e
        }
    }

    private fun enableReplies(g: BluetoothGatt, notify: BluetoothGattCharacteristic, indicate: Boolean) {
        if (!g.setCharacteristicNotification(notify, true)) throw IOException("The adapter refused to send replies (notifications).")
        // the switch on the adapter's side; a few adapters send replies without one
        val cccd = notify.getDescriptor(CCCD) ?: return
        val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        step("turning on replies", OP_TIMEOUT_MS) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { cccd.value = value; g.writeDescriptor(cccd) }
        }
    }

    /** Start one GATT operation with [begin] (false = refused) and wait for its callback. */
    private fun <T> step(what: String, timeoutMs: Long, begin: () -> T): T {
        if (aborted) throw IOException("Connection cancelled")
        val p = Pending(what)
        pending = p
        try {
            val started = begin()
            if (started == false) throw IOException("Bluetooth LE: $what couldn't start")
            if (!p.done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("Bluetooth LE: no answer to $what")
            if (aborted) throw IOException("Connection cancelled")
            if (!p.ok) throw IOException("Bluetooth LE: $what failed${if (p.detail.isEmpty()) "" else " (${p.detail})"}")
            return started
        } finally {
            if (pending === p) pending = null
        }
    }

    /** Like [step], for one that may fail: false instead of an exception (unless cancelled). */
    private fun stepOptional(what: String, timeoutMs: Long, begin: () -> Boolean): Boolean = try {
        step(what, timeoutMs, begin)
        true
    } catch (e: IOException) {
        if (aborted) throw e
        false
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

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                pending?.takeIf { it.what == "connect" }?.finish(true)
                return
            }
            // disconnected (or a failed connect): wake whoever waits, and end the reply stream
            connected = false
            input.close()
            pending?.finish(false, "disconnected, status $status")
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleElm327Connection.mtu = mtu
            pending?.finish(status == BluetoothGatt.GATT_SUCCESS, "status $status")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            pending?.finish(status == BluetoothGatt.GATT_SUCCESS, "status $status")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.finish(status == BluetoothGatt.GATT_SUCCESS, "status $status")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.finish(status == BluetoothGatt.GATT_SUCCESS, "status $status")
        }

        // Android 13+ calls this one only (it's overridden without calling super, so never both)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            input.offer(value)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") c.value?.let { input.offer(it.copyOf()) }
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
            val g = gatt ?: throw IOException("Not connected")
            val c = writeChar ?: throw IOException("Not connected")
            for (packet in BleUart.packets(bytes, BleUart.payloadFor(mtu))) {
                step("sending a command", OP_TIMEOUT_MS) { writePacket(g, c, packet) }
            }
        }
    }

    private fun writePacket(g: BluetoothGatt, c: BluetoothGattCharacteristic, packet: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) g.writeCharacteristic(c, packet, writeType) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") run { c.writeType = writeType; c.value = packet; g.writeCharacteristic(c) }

    /**
     * Cancel from another thread: a connect in progress fails at once with an IOException, and a
     * connection that is already open is closed. An aborted instance can't be reused.
     */
    fun abort() {
        aborted = true
        closeTransport()
    }

    override fun closeTransport() {
        connected = false
        input.close()
        pending?.finish(false, "closed")
        val g = gatt ?: return
        gatt = null
        g.disconnect()
        g.close() // no callbacks after this, so the reply stream was ended above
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
    }
}
