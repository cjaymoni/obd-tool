package com.obdreader.app

import android.content.Context

/**
 * Remembers the last Bluetooth adapter that connected successfully, and whether to connect to it
 * by itself when the app opens. Stored in the app's private preferences, so it survives restarts.
 *
 * Functionality side. [ObdController] uses it; the UI reads and changes the setting through
 * [ObdController.autoConnect], [ObdController.lastAdapterName] and [ObdController.forgetAdapter].
 */
object AutoConnect {
    private const val PREFS = "obd_controller"
    private const val KEY_ENABLED = "auto_connect"
    private const val KEY_ADDRESS = "last_adapter_address"
    private const val KEY_NAME = "last_adapter_name"
    private const val KEY_NO_AUTO_VIN = "no_auto_vin_adapters"

    /** The adapter to try: its Bluetooth address and the name it had when it last connected. */
    data class Adapter(val address: String, val name: String)

    /** Why a launch didn't auto-connect (logged, so a "why didn't it connect?" is easy to answer). */
    enum class Skip(val reason: String) {
        DISABLED("turned off in settings"),
        NO_SAVED_ADAPTER("no adapter has connected yet"),
        NO_PERMISSION("Bluetooth permission not granted"),
        BLUETOOTH_OFF("Bluetooth is off"),
        NOT_PAIRED("the last adapter is no longer paired"),
        BUSY("already connected or connecting"),
    }

    sealed class Decision {
        data class Connect(val address: String) : Decision()
        data class Wait(val skip: Skip) : Decision()
    }

    /**
     * Whether to connect on launch. Pure, so the rules are easy to check:
     * only when it's on, an adapter is remembered, Bluetooth is usable, the adapter is still
     * paired, and nothing else is connecting.
     */
    fun decide(
        enabled: Boolean,
        saved: Adapter?,
        hasPermission: Boolean,
        bluetoothOn: Boolean,
        pairedAddresses: Set<String>,
        offline: Boolean,
    ): Decision = when {
        !enabled -> Decision.Wait(Skip.DISABLED)
        saved == null -> Decision.Wait(Skip.NO_SAVED_ADAPTER)
        !offline -> Decision.Wait(Skip.BUSY)
        !hasPermission -> Decision.Wait(Skip.NO_PERMISSION)
        !bluetoothOn -> Decision.Wait(Skip.BLUETOOTH_OFF)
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

    /** True if [address] dropped out while reading the VIN by itself, so it isn't asked again ([VinAutoRead]). */
    fun skipsAutoVin(ctx: Context, address: String): Boolean =
        prefs(ctx).getStringSet(KEY_NO_AUTO_VIN, emptySet()).orEmpty().any { it.equals(address, ignoreCase = true) }

    fun markSkipsAutoVin(ctx: Context, address: String) {
        val now = prefs(ctx).getStringSet(KEY_NO_AUTO_VIN, emptySet()).orEmpty() + address.uppercase()
        prefs(ctx).edit().putStringSet(KEY_NO_AUTO_VIN, now).apply() // a copy: never mutate the returned set
    }

    fun forget(ctx: Context) = prefs(ctx).edit().remove(KEY_ADDRESS).remove(KEY_NAME).apply()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
