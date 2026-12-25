package com.mahanytt.decimalbattery.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import java.io.FileInputStream
import java.io.IOException
import kotlin.math.abs
import kotlin.math.floor

enum class FuelGaugeBackend(val displayName: String, val badgeLabel: String) {
    SAMSUNG_MAX77775("Samsung max77775 raw_soc", "MAX77775 \u00B7 0.01%"),
    OEM_RAW_SOC("Hardware capacity_raw / soc_decimal", "Hardware raw SOC"),
    CHARGE_COUNTER("BatteryManager charge_counter", "Charge counter"),
    INTEGER_FALLBACK("Android OS integer fallback", "Whole percent only")
}

data class BatterySnapshot(
    val percent: Double,
    val intCapacity: Int,
    val rawSoc: Int?,
    val capacityMax: Int?,
    val source: String,
    val backend: FuelGaugeBackend = FuelGaugeBackend.INTEGER_FALLBACK
) {
    /** One UI adds its "!" next to the number at this level while the phone is off the charger. */
    val isCritical: Boolean get() = intCapacity <= CRITICAL_LEVEL

    companion object {
        const val CRITICAL_LEVEL = 4
    }
}

data class HardwareTelemetry(
    val snapshot: BatterySnapshot,
    val voltageMv: Int?,
    val currentMa: Int?,
    val powerWatts: Double?,
    val tempCelsius: Double?,
    val status: String?,
    val directSysfsReadable: Boolean
)

/**
 * Multi-OEM hardware fuel gauge reader:
 * 1. Samsung sec_battery (`batt_read_raw_soc` / `batt_capacity_max`) using the exact
 *    kernel scaling formula: `clamp(batt_read_raw_soc * 10.0 / batt_capacity_max, 0.0, 100.0)`
 * 2. Pixel / Maxim / Qualcomm / Xiaomi / OnePlus / Nothing / Motorola (`capacity_raw` / `soc_decimal`),
 *    see [RawSocCalibration]
 * 3. Universal Android `charge_counter / charge_full` fallback anchored to OS `capacity`
 */
object FuelGaugeReader {
    private const val BATTERY = "/sys/class/power_supply/battery"
    private const val BATTERY_RESOLVED =
        "/sys/devices/platform/samsung_mobile_device/samsung_mobile_device:battery/power_supply/battery"
    private const val DEFAULT_CAPACITY_MAX = 978
    private val CAPACITY_MAX_RANGE = 800..1050
    private const val CAPACITY_MAX_TTL_MS = 60_000L
    private const val MISSING_NODE_RETRY_MS = 10_000L
    private const val DEFAULT_CACHE_MS = 150L

    /**
     * A sysfs value that can live at one of several paths. It remembers which path answered, so a
     * poll costs a single open() instead of probing every candidate, and leaves missing nodes
     * alone for a while.
     */
    private class Node(private val candidates: List<String>) {
        @Volatile
        var path: String? = null
            private set
        @Volatile
        private var retryAtMs = 0L

        fun read(): String? {
            path?.let { known ->
                readFile(known)?.let { return it }
                path = null
            }
            val now = SystemClock.elapsedRealtime()
            if (now < retryAtMs) return null
            for (candidate in candidates) {
                val value = readFile(candidate) ?: continue
                path = candidate
                return value
            }
            retryAtMs = now + MISSING_NODE_RETRY_MS
            return null
        }

        fun readInt(): Int? = read()?.toIntOrNull()
        fun readLong(): Long? = read()?.toLongOrNull()

        fun forget() {
            path = null
            retryAtMs = 0L
        }
    }

    private fun batteryNode(vararg names: String) =
        Node(names.flatMap { listOf("$BATTERY/$it", "$BATTERY_RESOLVED/$it") })

    private val capacityNode = batteryNode("capacity")
    private val capacityMaxNode = batteryNode("batt_capacity_max")
    private val samsungRawNode = batteryNode("batt_read_raw_soc")
    private val chargeCounterNode = batteryNode("charge_counter")
    private val chargeFullNode = batteryNode("charge_full", "charge_full_design")
    private val voltageNode = batteryNode("voltage_now")
    private val currentNode = batteryNode("current_now")
    private val tempNode = batteryNode("temp")
    private val statusNode = batteryNode("status")
    private val genericRawNode = Node(
        listOf(BATTERY, BATTERY_RESOLVED).plus(
            listOf("bms", "maxfg", "max1720x_battery", "fg", "fuelgauge", "qcom-battery")
                .map { "/sys/class/power_supply/$it" }
        ).flatMap { listOf("$it/capacity_raw", "$it/soc_decimal") }
    )
    private val allNodes = listOf(
        capacityNode, capacityMaxNode, samsungRawNode, chargeCounterNode, chargeFullNode,
        voltageNode, currentNode, tempNode, statusNode, genericRawNode
    )

    @Volatile
    private var cachedSnapshot: BatterySnapshot? = null
    @Volatile
    private var cachedAtMs: Long = 0L
    @Volatile
    private var cachedCapacityMax: Int = 0
    @Volatile
    private var capacityMaxAtMs: Long = 0L
    @Volatile
    private var genericDivisor: Double? = null

    /**
     * How long [readSnapshot] may hand out the last reading. A background sampler raises this so
     * draw calls never touch the fuel gauge themselves; see [resetCacheLifetime].
     */
    @Volatile
    var cacheLifetimeMs: Long = DEFAULT_CACHE_MS

    fun resetCacheLifetime() {
        cacheLifetimeMs = DEFAULT_CACHE_MS
    }

    /** Probe every node again on the next read, for example right after access was granted. */
    fun forgetNodes() {
        allNodes.forEach(Node::forget)
        cachedAtMs = 0L
    }

    private fun readFile(path: String): String? {
        return try {
            FileInputStream(path).use { input ->
                val buffer = ByteArray(64)
                val length = input.read(buffer)
                if (length <= 0) null else String(buffer, 0, length, Charsets.US_ASCII).trim().ifEmpty { null }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun normalizeVoltageMv(raw: Int): Int = if (raw > 100_000) raw / 1000 else raw

    private fun normalizeCurrentMa(raw: Int): Int = if (abs(raw) >= 10_000) raw / 1000 else raw

    private fun batteryManager(context: Context?): BatteryManager? = runCatching {
        context?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    }.getOrNull()

    private fun calibrateGeneric(raw: Int, osCapacity: Int?): Double? {
        val reading = RawSocCalibration.calibrate(raw, osCapacity, genericDivisor) ?: return null
        if (reading.certain) genericDivisor = reading.divisor
        return reading.percent
    }

    fun canReadDirectSysfs(): Boolean =
        samsungRawNode.readInt() != null || genericRawNode.readInt() != null

    /** Reads the current decimal percentage, or returns the last one while it is fresh enough. */
    fun readSnapshot(
        context: Context? = null,
        forceRefresh: Boolean = false,
        fallbackCapMax: Int = DEFAULT_CAPACITY_MAX
    ): BatterySnapshot {
        val now = SystemClock.elapsedRealtime()
        val previous = cachedSnapshot
        if (!forceRefresh && previous != null && now - cachedAtMs < cacheLifetimeMs) return previous

        val osCapacity = capacityNode.readInt() ?: runCatching {
            batteryManager(context)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull()?.takeIf { it in 0..100 }

        val snapshot = readSamsung(osCapacity, fallbackCapMax, now)
            ?: readGeneric(osCapacity)
            ?: readChargeCounter(context, osCapacity)
            ?: (osCapacity ?: previous?.intCapacity ?: 50).let { level ->
                BatterySnapshot(
                    percent = level.toDouble(),
                    intCapacity = level,
                    rawSoc = null,
                    capacityMax = null,
                    source = "OS integer fallback"
                )
            }

        cachedSnapshot = snapshot
        cachedAtMs = now
        return snapshot
    }

    private fun readSamsung(osCapacity: Int?, fallbackCapMax: Int, now: Long): BatterySnapshot? {
        val raw = samsungRawNode.readInt()?.takeIf { it >= 0 } ?: return null

        // batt_capacity_max only moves when a full charge recalibrates it.
        if (cachedCapacityMax == 0 || now - capacityMaxAtMs > CAPACITY_MAX_TTL_MS) {
            capacityMaxNode.readInt()?.takeIf { it in CAPACITY_MAX_RANGE }?.let {
                cachedCapacityMax = it
                capacityMaxAtMs = now
            }
        }
        val exactMax = cachedCapacityMax.takeIf { it > 0 }
        val capacityMax = exactMax ?: fallbackCapMax.coerceIn(CAPACITY_MAX_RANGE)

        var percent = samsungPercent(raw, capacityMax)
        if (exactMax == null && osCapacity != null) {
            // With a guessed maximum the result can sit just across a whole percent from the OS.
            val whole = floor(percent).toInt()
            if (whole == osCapacity - 1) percent = osCapacity.toDouble()
            if (whole == osCapacity + 1) percent = osCapacity + 0.99
        }
        return BatterySnapshot(
            percent = percent,
            intCapacity = osCapacity ?: floor(percent).toInt(),
            rawSoc = raw,
            capacityMax = capacityMax,
            source = if (exactMax != null) "max77775 raw_soc" else "raw_soc (cached max)",
            backend = FuelGaugeBackend.SAMSUNG_MAX77775
        )
    }

    private fun samsungPercent(raw: Int, capacityMax: Int): Double =
        (raw * 10.0 / capacityMax).coerceIn(0.0, 100.0)

    private fun readGeneric(osCapacity: Int?): BatterySnapshot? {
        val raw = genericRawNode.readInt() ?: return null
        val percent = calibrateGeneric(raw, osCapacity) ?: return null
        return BatterySnapshot(
            percent = percent,
            intCapacity = osCapacity ?: floor(percent).toInt(),
            rawSoc = raw,
            capacityMax = null,
            source = genericRawNode.path?.substringAfter("/power_supply/") ?: "capacity_raw",
            backend = FuelGaugeBackend.OEM_RAW_SOC
        )
    }

    private fun readChargeCounter(context: Context?, osCapacity: Int?): BatterySnapshot? {
        val counter = chargeCounterNode.readLong() ?: runCatching {
            batteryManager(context)?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        }.getOrNull()
        val full = chargeFullNode.readLong()?.takeIf { it > 100_000L } ?: ratedCapacityUah(context)
        if (counter == null || counter <= 0L || full == null) return null

        var percent = (counter * 100.0 / full).coerceIn(0.0, 100.0)
        val whole = floor(percent)
        if (osCapacity != null && whole.toInt() != osCapacity) {
            percent = (osCapacity + (percent - whole)).coerceIn(0.0, 100.0)
        }
        return BatterySnapshot(
            percent = percent,
            intCapacity = osCapacity ?: whole.toInt(),
            rawSoc = null,
            capacityMax = null,
            source = "charge_counter / charge_full",
            backend = FuelGaugeBackend.CHARGE_COUNTER
        )
    }

    @Volatile
    private var cachedRatedCapacityUah: Long? = null

    /** The battery size the manufacturer ships in the framework's power profile. */
    private fun ratedCapacityUah(context: Context?): Long? {
        cachedRatedCapacityUah?.let { return it.takeIf { size -> size > 0L } }
        if (context == null) return null
        val size = runCatching {
            val profile = Class.forName("com.android.internal.os.PowerProfile")
            val mah = profile.getMethod("getBatteryCapacity")
                .invoke(profile.getConstructor(Context::class.java).newInstance(context)) as Double
            (mah * 1000.0).toLong()
        }.getOrDefault(0L)
        cachedRatedCapacityUah = size
        return size.takeIf { it > 100_000L }
    }

    private fun statusCodeToString(code: Int): String? = when (code) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
        BatteryManager.BATTERY_STATUS_FULL -> "Full"
        else -> null
    }

    /**
     * Reads complete hardware telemetry for the companion app dashboard. The sticky battery
     * broadcast and BatteryManager always work; sysfs or root add precision when available.
     */
    fun readTelemetry(context: Context): HardwareTelemetry {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val osVoltageMv = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val osTempC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it in -499..1499 }?.div(10.0)
        val osStatus = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)?.let(::statusCodeToString)
        val osCurrentMa = runCatching {
            batteryManager(context)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()?.takeIf { it != Int.MIN_VALUE && abs(it) <= 20_000_000 }?.let(::normalizeCurrentMa)

        if (canReadDirectSysfs()) {
            return telemetry(
                snapshot = readSnapshot(context, forceRefresh = true),
                voltageMv = voltageNode.readInt()?.let(::normalizeVoltageMv) ?: osVoltageMv,
                currentMa = currentNode.readInt()?.let(::normalizeCurrentMa) ?: osCurrentMa,
                tempCelsius = tempNode.readInt()?.div(10.0) ?: osTempC,
                status = statusNode.read() ?: osStatus,
                direct = true
            )
        }

        val root = RootHelper.readFuelGaugeViaRoot()
        if (root != null) {
            val osLevel = root["cap"]?.toIntOrNull()
                ?: sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it in 0..100 }
            return telemetry(
                snapshot = rootSnapshot(root, osLevel) ?: readSnapshot(context, forceRefresh = true),
                voltageMv = root["v"]?.toIntOrNull()?.let(::normalizeVoltageMv) ?: osVoltageMv,
                currentMa = root["c"]?.toIntOrNull()?.let(::normalizeCurrentMa) ?: osCurrentMa,
                tempCelsius = root["t"]?.toIntOrNull()?.div(10.0) ?: osTempC,
                status = root["st"]?.ifBlank { null } ?: osStatus,
                direct = false
            )
        }

        return telemetry(
            snapshot = readSnapshot(context, forceRefresh = true),
            voltageMv = osVoltageMv,
            currentMa = osCurrentMa,
            tempCelsius = osTempC,
            status = osStatus,
            direct = false
        )
    }

    private fun rootSnapshot(root: Map<String, String>, osLevel: Int?): BatterySnapshot? {
        root["raw"]?.toIntOrNull()?.let { raw ->
            val capacityMax = root["max"]?.toIntOrNull()?.takeIf { it in CAPACITY_MAX_RANGE } ?: DEFAULT_CAPACITY_MAX
            val percent = samsungPercent(raw, capacityMax)
            return BatterySnapshot(
                percent = percent,
                intCapacity = osLevel ?: floor(percent).toInt(),
                rawSoc = raw,
                capacityMax = capacityMax,
                source = "max77775 (root)",
                backend = FuelGaugeBackend.SAMSUNG_MAX77775
            )
        }
        val raw = root["gen_raw"]?.toIntOrNull() ?: return null
        val percent = calibrateGeneric(raw, osLevel) ?: return null
        return BatterySnapshot(
            percent = percent,
            intCapacity = osLevel ?: floor(percent).toInt(),
            rawSoc = raw,
            capacityMax = null,
            source = "${root["gen_node"] ?: "capacity_raw"} (root)",
            backend = FuelGaugeBackend.OEM_RAW_SOC
        )
    }

    private fun telemetry(
        snapshot: BatterySnapshot,
        voltageMv: Int?,
        currentMa: Int?,
        tempCelsius: Double?,
        status: String?,
        direct: Boolean
    ) = HardwareTelemetry(
        snapshot = snapshot,
        voltageMv = voltageMv,
        currentMa = currentMa,
        powerWatts = if (voltageMv != null && currentMa != null) voltageMv * currentMa.toDouble() / 1_000_000.0 else null,
        tempCelsius = tempCelsius,
        status = status,
        directSysfsReadable = direct
    )
}
