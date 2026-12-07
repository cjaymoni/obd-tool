package com.obdreader.app

import android.content.Context

/**
 * Remembers the last adapter (Bluetooth, Wi-Fi or USB) that connected successfully, and whether to connect
 * to it by itself when the app opens. Stored in the app's private preferences, so it survives restarts.
 *
 * Functionality side. [ObdController] uses it; the UI reads and changes the setting through
 * [ObdController.autoConnect], [ObdController.lastAdapterName] and [ObdController.forgetAdapter].
 */
object AutoConnect {
    private const val PREFS = "obd_controller"
    private const val KEY_ENABLED = "auto_connect"
    private const val KEY_ADDRESS = "last_adapter_address"
    private const val KEY_NAME = "last_adapter_name"
    /**
     * v2: the first version skipped an adapter after a single drop-out. Those v1 entries aren't
     * carried over (so they stop counting); forget() removes the old key.
     */
    private const val KEY_NO_AUTO_VIN = "no_auto_vin_adapters_v2"
    private const val KEY_NO_AUTO_VIN_V1 = "no_auto_vin_adapters"
    private const val KEY_AUTO_VIN_STRIKES = "auto_vin_strike_adapters"

    /**
     * The adapter to try: its Bluetooth address, or a Wi-Fi adapter's [WifiAddress.key], and the
     * name it had when it last connected.
     */
    data class Adapter(val address: String, val name: String) {
        /** The Wi-Fi address, or null for a Bluetooth adapter. */
        val wifi: WifiAddress? get() = WifiAddress.fromKey(address)
        /** The Bluetooth LE adapter's address, or null for another kind. */
        val ble: String? get() = BleUart.addressFromKey(address)
        /** True for a USB cable. */
        val usb: Boolean get() = UsbAdapter.isKey(address)
    }

    /** Why a launch didn't auto-connect (logged, so a "why didn't it connect?" is easy to answer). */
    enum class Skip(val reason: String) {
        DISABLED("turned off in settings"),
        NO_SAVED_ADAPTER("no adapter has connected yet"),
        NO_PERMISSION("Bluetooth permission not granted"),
        BLUETOOTH_OFF("Bluetooth is off"),
        NOT_PAIRED("the last adapter is no longer paired"),
        BUSY("already connected or connecting"),
        NO_WIFI("the phone isn't on an adapter's Wi-Fi (one without internet)"),
        USB_NOT_PLUGGED_IN("the USB adapter isn't plugged in"),
    }

    sealed class Decision {
        data class Connect(val address: String) : Decision() {
            /** The Wi-Fi adapter to connect to, or null for a Bluetooth one. */
            val wifi: WifiAddress? get() = WifiAddress.fromKey(address)
            /** The Bluetooth LE adapter's address, or null for another kind. */
            val ble: String? get() = BleUart.addressFromKey(address)
            /** True for a USB cable: connect to the plugged-in device with this [UsbAdapter.keyFor]. */
            val usb: Boolean get() = UsbAdapter.isKey(address)
        }
        data class Wait(val skip: Skip) : Decision()
    }

    /**
     * Whether to connect on launch. Pure, so the rules are easy to check:
     * only when it's on, an adapter is remembered and nothing else is connecting; then for Bluetooth,
     * when Bluetooth is usable and (Bluetooth Classic only) the adapter is still paired, and for Wi-Fi, when [onAdapterWifi]:
     * the phone is on a Wi-Fi like the adapter's ([WifiNetworks.onAdapterLikeWifi]), so it isn't tried
     * on home Wi-Fi every time the app opens, and for a USB cable, when it's plugged in ([usbPlugged]: the
     * [UsbAdapter.keyFor] of each USB adapter plugged in now). USB needs neither Bluetooth nor Wi-Fi.
     */
    fun decide(
        enabled: Boolean,
        saved: Adapter?,
        hasPermission: Boolean,
        bluetoothOn: Boolean,
        pairedAddresses: Set<String>,
        offline: Boolean,
        onAdapterWifi: Boolean = false,
        usbPlugged: Set<String> = emptySet(),
    ): Decision = when {
        !enabled -> Decision.Wait(Skip.DISABLED)
        saved == null -> Decision.Wait(Skip.NO_SAVED_ADAPTER)
        !offline -> Decision.Wait(Skip.BUSY)
        saved.usb -> if (saved.address in usbPlugged) Decision.Connect(saved.address) else Decision.Wait(Skip.USB_NOT_PLUGGED_IN)
        saved.wifi != null -> if (onAdapterWifi) Decision.Connect(saved.address) else Decision.Wait(Skip.NO_WIFI)
        !hasPermission -> Decision.Wait(Skip.NO_PERMISSION)
        !bluetoothOn -> Decision.Wait(Skip.BLUETOOTH_OFF)
        saved.ble != null -> Decision.Connect(saved.address) // BLE adapters aren't paired: just try it
        pairedAddresses.none { it.equals(saved.address, ignoreCase = true) } -> Decision.Wait(Skip.NOT_PAIRED)
        else -> Decision.Connect(saved.address)
    }

    /** On by default: the issue asks for it to just work, with a way to turn it off. */
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply()

    fun saved(ctx: Context): Adapter? {
        val p = prefs(ctx)
        val address = p.getString(KEY_ADDRESS, null)?.takeIf { it.isNotBlank() } ?: return null
        return Adapter(address, p.getString(KEY_NAME, null).orEmpty().ifBlank { address })
    }

    fun remember(ctx: Context, adapter: Adapter) {
        require(adapter.address.isNotBlank()) { "Adapter address is blank" }
        prefs(ctx).edit().putString(KEY_ADDRESS, adapter.address).putString(KEY_NAME, adapter.name).apply()
    }

    /**
     * True if [address] dropped out during automatic VIN reads twice in a row, so it isn't asked by
     * itself any more. Both lists hold at most one entry per adapter ever used.
     */
    fun skipsAutoVin(ctx: Context, address: String): Boolean =
        stringSet(ctx, KEY_NO_AUTO_VIN).any { it.equals(address, ignoreCase = true) }

    /**
     * [address] dropped out during an automatic VIN read. Worker thread.
     * @return true if that was its second strike in a row, so it's skipped from now on.
     */
    @Synchronized // read-modify-write: must not interleave with forget() on the main thread
    fun strikeAutoVin(ctx: Context, address: String): Boolean {
        val (strikes, skipped) = VinAutoRead.afterStrike(stringSet(ctx, KEY_AUTO_VIN_STRIKES), stringSet(ctx, KEY_NO_AUTO_VIN), address)
        prefs(ctx).edit().putStringSet(KEY_AUTO_VIN_STRIKES, strikes).putStringSet(KEY_NO_AUTO_VIN, skipped).apply()
        return skipped.any { it.equals(address, ignoreCase = true) }
    }

    /** An automatic VIN read on [address] went fine: earlier strikes no longer count. */
    @Synchronized
    fun clearAutoVinStrikes(ctx: Context, address: String) {
        val strikes = stringSet(ctx, KEY_AUTO_VIN_STRIKES)
        if (strikes.none { it.equals(address, ignoreCase = true) }) return
        prefs(ctx).edit().putStringSet(KEY_AUTO_VIN_STRIKES, strikes.filterNot { it.equals(address, ignoreCase = true) }.toSet()).apply()
    }

    /** Also forgets which adapters skip the automatic VIN read, so a fresh start reads it again. */
    @Synchronized
    fun forget(ctx: Context) = prefs(ctx).edit().remove(KEY_ADDRESS).remove(KEY_NAME)
        .remove(KEY_AUTO_VIN_STRIKES).remove(KEY_NO_AUTO_VIN).remove(KEY_NO_AUTO_VIN_V1).apply()

    /** A copy of a stored set: the one SharedPreferences returns must never be changed. */
    private fun stringSet(ctx: Context, key: String): Set<String> = prefs(ctx).getStringSet(key, emptySet()).orEmpty().toSet()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
