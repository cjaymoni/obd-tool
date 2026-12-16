package com.obdreader.app

import android.content.Context

/**
 * Remembers the last adapter (Bluetooth, Wi-Fi or USB) that connected successfully, the name of each
 * adapter that has connected, which adapters were forgotten, and whether to connect by itself when the
 * app opens. Stored in the app's private preferences, so it survives restarts. With several saved cars it
 * orders the adapters to try on launch: the current car's, the last one that connected, then the other
 * cars' ([candidates], [plan]).
 *
 * Functionality side. [ObdController] uses it; the UI reads and changes the setting through
 * [ObdController.autoConnect], [ObdController.lastAdapterName], [ObdController.carAdapterName] and
 * [ObdController.forgetAdapter].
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
    /** Adapters [forget] said not to auto-connect to, until each connects again. */
    private const val KEY_FORGOTTEN = "forgotten_adapters"
    /** One entry per adapter that has connected: this prefix plus its key, holding its name. */
    private const val KEY_NAME_PREFIX = "adapter_name:"

    /**
     * At most this many adapters are tried in a row on launch, stopping at the first that connects. An
     * adapter that isn't there can take 20–40 s to give up on, so more would keep the app "Connecting…"
     * for minutes; three covers a phone shared between a few cars.
     */
    const val MAX_TRIES = 3

    /**
     * No new adapter is tried once this long has passed since auto-connect began (the one being tried
     * then is let finish, since it may be about to connect). With [MAX_TRIES] it keeps the whole thing
     * to about a minute and a half at worst, usually much less.
     */
    const val NEW_TRY_CUTOFF_MS = 45_000L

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

    /**
     * A saved car as auto-connect sees it: [adapterKey] is its [Car.adapterKey] (null = no adapter yet),
     * [lastUsedMs] its [Car.lastUsedMs]. Kept apart from [Car] so these rules need nothing else.
     */
    data class CarAdapter(val adapterKey: String?, val lastUsedMs: Long)

    /** Why a launch didn't auto-connect (logged, so a "why didn't it connect?" is easy to answer). */
    enum class Skip(val reason: String) {
        DISABLED("turned off in settings"),
        NO_SAVED_ADAPTER("no adapter has connected yet"),
        NO_PERMISSION("Bluetooth permission not granted"),
        BLUETOOTH_OFF("Bluetooth is off"),
        NOT_PAIRED("the adapter is no longer paired"),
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
     * What auto-connect on launch does: try [tries] in order, stopping at the first that connects; [skipped]
     * are the adapters left out and why (logged). [tries] empty = connect to nothing, because of [wait].
     * [beyondCap] = candidates not looked at because [MAX_TRIES] were already planned (logged).
     */
    data class Plan(
        val tries: List<Adapter>,
        val skipped: List<Pair<Adapter, Skip>>,
        val wait: Skip?,
        val beyondCap: List<Adapter> = emptyList(),
    )

    /**
     * One auto-connect, going from adapter to adapter: [next] gives the first, [failed] says what to do
     * when one fails. Not thread-safe: the controller uses it on the main thread only. Pure.
     * @param startedMs when it began, on a clock that doesn't jump (the controller uses elapsed real time).
     */
    class Run(tries: List<Adapter>, private val startedMs: Long) {
        private val remaining = ArrayDeque(tries)
        private val tried = mutableListOf<String>()

        /** What to do after a failed try. */
        sealed class Step {
            data class TryNext(val adapter: Adapter) : Step()
            /** Stop: go offline with [detail]; [untried] were left because time ran out (logged). */
            data class GiveUp(val detail: String, val untried: List<Adapter>) : Step()
        }

        /** The next adapter to try, or null when none is left. */
        fun next(): Adapter? = remaining.removeFirstOrNull()?.also { tried += it.name }

        /** The try in progress failed for [reason] at [nowMs]: the next adapter, while [mayTryAnother], else give up. */
        fun failed(reason: String, nowMs: Long): Step {
            if (remaining.isNotEmpty() && mayTryAnother(startedMs, nowMs)) return Step.TryNext(next()!!)
            return Step.GiveUp(failureDetail(reason, tried), remaining.toList())
        }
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

    /**
     * The adapters auto-connect may try, best first: the [current] car's (so choosing a car offline makes
     * its adapter the first), then the [last] one that connected, then the other saved [cars]' (most
     * recently used first). Each adapter once, as two cars may share one; none in [forgotten] (see
     * [afterForget]); cars without an adapter add nothing. [nameOf] names a car's adapter; the last one
     * keeps its own name. Pure.
     */
    fun candidates(
        current: CarAdapter?,
        last: Adapter?,
        cars: List<CarAdapter>,
        forgotten: Set<String>,
        nameOf: (String) -> String,
    ): List<Adapter> {
        val keys = buildList {
            current?.adapterKey?.let(::add)
            last?.address?.let(::add)
            cars.sortedByDescending { it.lastUsedMs }.forEach { car -> car.adapterKey?.let(::add) }
        }
        val seen = mutableSetOf<String>()
        return keys.filter { it.isNotBlank() && !isIn(it, forgotten) && seen.add(it.uppercase()) }
            .map { key -> if (last != null && key.equals(last.address, ignoreCase = true)) last else Adapter(key, nameOf(key)) }
    }

    /**
     * Which of [candidates] to try on launch, by the same rules as [decide] for each: at most [maxTries]
     * of those that can be tried now, in order. [onAdapterWifi] says whether the phone is on a Wi-Fi like
     * that adapter's. Pure.
     */
    fun plan(
        enabled: Boolean,
        candidates: List<Adapter>,
        hasPermission: Boolean,
        bluetoothOn: Boolean,
        pairedAddresses: Set<String>,
        offline: Boolean,
        onAdapterWifi: (WifiAddress) -> Boolean = { false },
        usbPlugged: Set<String> = emptySet(),
        maxTries: Int = MAX_TRIES,
    ): Plan {
        require(maxTries > 0) { "maxTries must be at least 1, was $maxTries" }
        when {
            !enabled -> return Plan(emptyList(), emptyList(), Skip.DISABLED)
            candidates.isEmpty() -> return Plan(emptyList(), emptyList(), Skip.NO_SAVED_ADAPTER)
            !offline -> return Plan(emptyList(), emptyList(), Skip.BUSY)
        }
        val tries = mutableListOf<Adapter>()
        val skipped = mutableListOf<Pair<Adapter, Skip>>()
        val beyondCap = mutableListOf<Adapter>()
        for (adapter in candidates) {
            if (tries.size >= maxTries) { beyondCap += adapter; continue }
            val onWifi = adapter.wifi?.let(onAdapterWifi) == true
            when (val d = decide(true, adapter, hasPermission, bluetoothOn, pairedAddresses, true, onWifi, usbPlugged)) {
                is Decision.Connect -> tries += adapter
                is Decision.Wait -> skipped += adapter to d.skip
            }
        }
        // nothing to try: the best candidate's reason, as with a single remembered adapter
        return Plan(tries, skipped, if (tries.isEmpty()) skipped.first().second else null, beyondCap)
    }

    /** Whether another adapter may still be tried, auto-connect having begun at [startedMs]. Pure. */
    fun mayTryAnother(startedMs: Long, nowMs: Long): Boolean = nowMs - startedMs < NEW_TRY_CUTOFF_MS

    /**
     * The state detail when auto-connect gave up, plain enough to show as is: [reason] is why the last adapter
     * failed (a sentence, see [ConnectFailure]); with more than one [tried], a sentence naming them follows (a
     * name shared by two adapters once). Always starts "Couldn't connect automatically:". Pure.
     */
    fun failureDetail(reason: String, tried: List<String>): String {
        val names = tried.distinct()
        val triedText = if (tried.size > 1) " Tried ${inWords(names)}." else ""
        return "$FAILURE_PREFIX ${ConnectFailure.sentence(reason)}$triedText"
    }

    /** "A", "A and B", "A, B and C". */
    private fun inWords(names: List<String>): String =
        if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()

    /** How [failureDetail] always starts, so a screen can tell an auto-connect failure from another state detail. */
    const val FAILURE_PREFIX = "Couldn't connect automatically:"

    /**
     * A name for an adapter known only by its [key] (e.g. a car's adapter restored from a backup, or last
     * connected before names were kept): a paired Bluetooth adapter's [pairedName] when there is one. Pure.
     */
    fun fallbackName(key: String, pairedName: String? = null): String {
        WifiAddress.fromKey(key)?.let { return "Wi-Fi adapter $it" }
        if (BleUart.addressFromKey(key) != null) return BleUart.displayName(null)
        if (UsbAdapter.isKey(key)) return "USB adapter"
        return pairedName?.takeIf { it.isNotBlank() } ?: "Bluetooth adapter $key"
    }

    /**
     * The forgotten set after "forget adapter": the [last] adapter and every saved car's ([carKeys]) are
     * added, so auto-connect waits for the next successful connection, as it did with one adapter. Pure.
     */
    fun afterForget(forgotten: Set<String>, last: String?, carKeys: Collection<String?>): Set<String> =
        (forgotten + listOfNotNull(last) + carKeys.filterNotNull()).filter { it.isNotBlank() }.toSet()

    /** The forgotten set once [key] has connected again: it's no longer forgotten. Pure. */
    fun afterRemember(forgotten: Set<String>, key: String): Set<String> =
        forgotten.filterNot { it.equals(key, ignoreCase = true) }.toSet()

    private fun isIn(key: String, keys: Set<String>) = keys.any { it.equals(key, ignoreCase = true) }

    /** On by default: the issue asks for it to just work, with a way to turn it off. */
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply()

    fun saved(ctx: Context): Adapter? {
        val p = prefs(ctx)
        val address = p.getString(KEY_ADDRESS, null)?.takeIf { it.isNotBlank() } ?: return null
        return Adapter(address, p.getString(KEY_NAME, null).orEmpty().ifBlank { address })
    }

    /** [adapter] connected: it's the last adapter, its name is kept, and it's no longer forgotten. */
    @Synchronized // read-modify-write of the forgotten set: must not interleave with forget()
    fun remember(ctx: Context, adapter: Adapter) {
        require(adapter.address.isNotBlank()) { "Adapter address is blank" }
        prefs(ctx).edit().putString(KEY_ADDRESS, adapter.address).putString(KEY_NAME, adapter.name)
            .putString(KEY_NAME_PREFIX + adapter.address, adapter.name)
            .putStringSet(KEY_FORGOTTEN, afterRemember(stringSet(ctx, KEY_FORGOTTEN), adapter.address)).apply()
    }

    /**
     * The name [key]'s adapter had when it last connected; null if it hasn't connected on this phone since
     * names were kept (unless it's the last adapter, whose name was always kept).
     */
    fun nameOf(ctx: Context, key: String): String? {
        prefs(ctx).getString(KEY_NAME_PREFIX + key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        return saved(ctx)?.takeIf { it.address.equals(key, ignoreCase = true) }?.name
    }

    /** Adapters not to auto-connect to (see [afterForget]). */
    fun forgotten(ctx: Context): Set<String> = stringSet(ctx, KEY_FORGOTTEN)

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

    /**
     * Forget the last adapter, and don't auto-connect to it or to any saved car's adapter ([carKeys]) until
     * each connects again (the cars keep their adapter: it's how a car without a VIN is recognised). Also
     * forgets which adapters skip the automatic VIN read, so a fresh start reads it again. Names are kept.
     */
    @Synchronized
    fun forget(ctx: Context, carKeys: Collection<String?> = emptyList()) {
        val forgotten = afterForget(stringSet(ctx, KEY_FORGOTTEN), saved(ctx)?.address, carKeys)
        prefs(ctx).edit().remove(KEY_ADDRESS).remove(KEY_NAME).putStringSet(KEY_FORGOTTEN, forgotten)
            .remove(KEY_AUTO_VIN_STRIKES).remove(KEY_NO_AUTO_VIN).remove(KEY_NO_AUTO_VIN_V1).apply()
    }

    /** A copy of a stored set: the one SharedPreferences returns must never be changed. */
    private fun stringSet(ctx: Context, key: String): Set<String> = prefs(ctx).getStringSet(key, emptySet()).orEmpty().toSet()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
