package com.mahanytt.decimalbattery.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

enum class FuelGaugeBackend(val displayName: String, val badgeLabel: String) {
    SAMSUNG_MAX77775("Samsung max77775 raw_soc", "MAX77775 \u00B7 0.01%"),
    OEM_RAW_SOC("Hardware capacity_raw / soc_decimal", "HW RAW_SOC"),
    CHARGE_COUNTER("BatteryManager charge_counter", "CHARGE_COUNTER"),
    INTEGER_FALLBACK("Android OS integer fallback", "OS INTEGER")
}

data class BatterySnapshot(
    val percent: Double,
    val intCapacity: Int,
    val rawSoc: Int?,
    val capacityMax: Int?,
    val chargeCounterUah: Long?,
    val chargeFullUah: Long?,
    val source: String,
    val backend: FuelGaugeBackend = FuelGaugeBackend.INTEGER_FALLBACK
)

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
 * 2. Pixel / Maxim / Qualcomm / Xiaomi / OnePlus / Nothing / Motorola (`capacity_raw` / `soc_decimal`)
 *    auto-calibrated against OS integer `capacity` (supports 0.01%, 0.1%, 0.001%, and Q8.8 RepSOC)
 * 3. Universal Android `charge_counter / charge_full` fallback anchored to OS `capacity`
 */
object FuelGaugeReader {
    private const val SYSFS_BATTERY = "/sys/class/power_supply/battery"
    private const val SYSFS_SAMSUNG_RESOLVED =
        "/sys/devices/platform/samsung_mobile_device/samsung_mobile_device:battery/power_supply/battery"

    private val OEM_POWER_SUPPLY_DIRS = listOf(
        "/sys/class/power_supply/battery",
        SYSFS_SAMSUNG_RESOLVED,
        "/sys/class/power_supply/bms",
        "/sys/class/power_supply/maxfg",
        "/sys/class/power_supply/max1720x_battery",
        "/sys/class/power_supply/fg",
        "/sys/class/power_supply/fuelgauge",
        "/sys/class/power_supply/qcom-battery"
    )

    private val GENERIC_RAW_NODES = listOf("capacity_raw", "soc_decimal")

    @Volatile
    private var cachedSnapshot: BatterySnapshot? = null
    @Volatile
    private var cachedTimestampMs: Long = 0L
    @Volatile
    private var cachedCapacityMax: Int = 0
    @Volatile
    private var cachedCapacityMaxTs: Long = 0L
    @Volatile
    private var cachedChargeFull: Long = 5_000_000L
    @Volatile
    private var cachedGenericNodePath: String? = null

    private fun readSysfsInt(path: String): Int? {
        return try {
            val f = File(path)
            if (!f.canRead()) return null
            f.readText().trim().toIntOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun readSysfsLong(path: String): Long? {
        return try {
            val f = File(path)
            if (!f.canRead()) return null
            f.readText().trim().toLongOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun readSysfsString(path: String): String? {
        return try {
            val f = File(path)
            if (!f.canRead()) return null
            f.readText().trim().ifEmpty { null }
        } catch (_: Throwable) {
            null
        }
    }

    private fun readFirstInt(vararg paths: String): Int? {
        for (p in paths) {
            val v = readSysfsInt(p)
            if (v != null) return v
        }
        return null
    }

    private fun readFirstLong(vararg paths: String): Long? {
        for (p in paths) {
            val v = readSysfsLong(p)
            if (v != null) return v
        }
        return null
    }

    private fun normalizeVoltageMv(raw: Int): Int = if (raw > 100_000) raw / 1000 else raw

    private fun normalizeCurrentMa(raw: Int): Int = if (abs(raw) >= 10_000) raw / 1000 else raw

    private fun findGenericRawSoc(): Pair<String, Int>? {
        cachedGenericNodePath?.let { path ->
            val v = readSysfsInt(path)
            if (v != null) return path to v
            cachedGenericNodePath = null
        }
        for (dir in OEM_POWER_SUPPLY_DIRS) {
            for (node in GENERIC_RAW_NODES) {
                val path = "$dir/$node"
                val v = readSysfsInt(path)
                if (v != null) {
                    cachedGenericNodePath = path
                    return path to v
                }
            }
        }
        return null
    }

    /**
     * Auto-calibrates raw fuel gauge units (0.01%, Q8.8 Maxim RepSOC, 0.1%, 0.001%)
     * against the OS integer battery percentage.
     */
    fun calibrateGenericRawSoc(raw: Int, osCapacity: Int?): Double? {
        if (raw < 0) return null
        val divisors = doubleArrayOf(100.0, 256.0, 10.0, 1000.0)
        if (osCapacity != null && osCapacity in 0..100) {
            var bestPct: Double? = null
            var bestDiff = Double.MAX_VALUE
            for (div in divisors) {
                val pct = raw / div
                if (pct in 0.0..100.5) {
                    val diff = abs(floor(pct) - osCapacity)
                    if (diff <= 1.2 && abs(pct - osCapacity) < bestDiff) {
                        bestDiff = abs(pct - osCapacity)
                        bestPct = pct.coerceIn(0.0, 100.0)
                    }
                }
            }
            if (bestPct != null) return bestPct
        }
        return when {
            raw in 0..1000 -> (raw / 10.0).coerceIn(0.0, 100.0)
            raw in 1001..10000 -> (raw / 100.0).coerceIn(0.0, 100.0)
            raw in 10001..25600 -> (raw / 256.0).coerceIn(0.0, 100.0)
            raw in 25601..100000 -> (raw / 1000.0).coerceIn(0.0, 100.0)
            else -> null
        }
    }

    fun canReadDirectSysfs(): Boolean {
        if (readFirstInt("$SYSFS_BATTERY/batt_read_raw_soc", "$SYSFS_SAMSUNG_RESOLVED/batt_read_raw_soc") != null) {
            return true
        }
        return findGenericRawSoc() != null
    }

    /**
     * Reads the current decimal battery percentage, cached briefly (150ms) so multiple
     * UI draws in the same frame don't hammer sysfs.
     */
    fun readSnapshot(
        context: Context? = null,
        forceRefresh: Boolean = false,
        fallbackCapMax: Int = 978
    ): BatterySnapshot {
        val now = System.currentTimeMillis()
        val prev = cachedSnapshot
        if (!forceRefresh && prev != null && (now - cachedTimestampMs) < 150L) {
            return prev
        }

        val bm = try {
            context?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        } catch (_: Throwable) {
            null
        }

        val sysCapacity = readFirstInt(
            "$SYSFS_BATTERY/capacity",
            "$SYSFS_SAMSUNG_RESOLVED/capacity"
        ) ?: try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        } catch (_: Throwable) {
            null
        }

        // Refresh capacity_max at most once every 60 seconds (only updates near full charge)
        var capMax = cachedCapacityMax
        if (capMax <= 0 || (now - cachedCapacityMaxTs) > 60_000L) {
            val freshMax = readFirstInt(
                "$SYSFS_BATTERY/batt_capacity_max",
                "$SYSFS_SAMSUNG_RESOLVED/batt_capacity_max"
            )
            if (freshMax != null && freshMax in 800..1050) {
                capMax = freshMax
                cachedCapacityMax = freshMax
                cachedCapacityMaxTs = now
            }
        }

        val samsungRawSoc = readFirstInt(
            "$SYSFS_BATTERY/batt_read_raw_soc",
            "$SYSFS_SAMSUNG_RESOLVED/batt_read_raw_soc"
        )
        val chargeCounter = readFirstLong(
            "$SYSFS_BATTERY/charge_counter",
            "$SYSFS_SAMSUNG_RESOLVED/charge_counter"
        ) ?: try {
            bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0L }
        } catch (_: Throwable) {
            null
        }
        val chargeFull = readFirstLong(
            "$SYSFS_BATTERY/charge_full",
            "$SYSFS_SAMSUNG_RESOLVED/charge_full",
            "$SYSFS_BATTERY/charge_full_design",
            "$SYSFS_SAMSUNG_RESOLVED/charge_full_design"
        ) ?: cachedChargeFull
        if (chargeFull > 100_000L) {
            cachedChargeFull = chargeFull
        }

        val effectiveCapMax = if (capMax in 800..1050) capMax else fallbackCapMax.coerceIn(800, 1050)

        val snap = when {
            samsungRawSoc != null && samsungRawSoc >= 0 -> {
                var scaled = (samsungRawSoc * 10.0 / effectiveCapMax).coerceIn(0.0, 100.0)
                if (capMax <= 0 && sysCapacity != null && sysCapacity in 0..100) {
                    val floorScaled = floor(scaled).toInt()
                    if (abs(floorScaled - sysCapacity) == 1) {
                        scaled = if (floorScaled < sysCapacity) sysCapacity.toDouble() else sysCapacity + 0.99
                    }
                }
                val intCap = sysCapacity ?: floor(scaled).toInt().coerceIn(0, 100)
                BatterySnapshot(
                    percent = scaled,
                    intCapacity = intCap,
                    rawSoc = samsungRawSoc,
                    capacityMax = if (capMax > 0) capMax else effectiveCapMax,
                    chargeCounterUah = chargeCounter,
                    chargeFullUah = chargeFull,
                    source = if (capMax > 0) "max77775 raw_soc" else "raw_soc (cached max)",
                    backend = FuelGaugeBackend.SAMSUNG_MAX77775
                )
            }

            else -> {
                val genericRaw = findGenericRawSoc()
                val genericPct = genericRaw?.let { calibrateGenericRawSoc(it.second, sysCapacity) }
                if (genericRaw != null && genericPct != null) {
                    val nodeLabel = genericRaw.first.substringAfter("/power_supply/")
                    val intCap = sysCapacity ?: floor(genericPct).toInt().coerceIn(0, 100)
                    BatterySnapshot(
                        percent = genericPct,
                        intCapacity = intCap,
                        rawSoc = genericRaw.second,
                        capacityMax = null,
                        chargeCounterUah = chargeCounter,
                        chargeFullUah = chargeFull,
                        source = nodeLabel,
                        backend = FuelGaugeBackend.OEM_RAW_SOC
                    )
                } else if (chargeCounter != null && chargeCounter > 0L && chargeFull > 100_000L) {
                    var pct = (chargeCounter * 100.0 / chargeFull).coerceIn(0.0, 100.0)
                    val intCap = sysCapacity ?: floor(pct).toInt().coerceIn(0, 100)
                    if (sysCapacity != null && sysCapacity in 0..100) {
                        val frac = pct - floor(pct)
                        if (floor(pct).toInt() != sysCapacity) {
                            pct = (sysCapacity + frac).coerceIn(0.0, 100.0)
                        }
                    }
                    BatterySnapshot(
                        percent = pct,
                        intCapacity = intCap,
                        rawSoc = null,
                        capacityMax = null,
                        chargeCounterUah = chargeCounter,
                        chargeFullUah = chargeFull,
                        source = "charge_counter / charge_full",
                        backend = FuelGaugeBackend.CHARGE_COUNTER
                    )
                } else {
                    val intCap = sysCapacity ?: prev?.intCapacity ?: 50
                    BatterySnapshot(
                        percent = intCap.toDouble(),
                        intCapacity = intCap,
                        rawSoc = null,
                        capacityMax = null,
                        chargeCounterUah = null,
                        chargeFullUah = null,
                        source = "OS integer fallback",
                        backend = FuelGaugeBackend.INTEGER_FALLBACK
                    )
                }
            }
        }

        cachedSnapshot = snap
        cachedTimestampMs = now
        return snap
    }

    fun toHundredths(percent: Double): Int {
        return (percent.coerceIn(0.0, 100.0) * 100.0).roundToInt()
    }

    /**
     * Formats the numeric percentage without '%' (e.g. "41.2" or "41.25", or "41,2").
     * Truncates to tenths/hundredths matching kernel floor behavior so 18.96% displays
     * as 18.9 (or 18.96) rather than rounding up to 19.0 while the OS reports 18%.
     */
    fun formatNumber(
        percent: Double,
        decimalPlaces: Int,
        keepHundredClean: Boolean = false,
        useCommaDecimal: Boolean = false
    ): String {
        val clamped = percent.coerceIn(0.0, 100.0)
        if (keepHundredClean && clamped >= 99.99) {
            return "100"
        }
        val formatted = if (decimalPlaces <= 1) {
            val tenths = floor(clamped * 10.0 + 1e-6) / 10.0
            String.format(Locale.US, "%.1f", tenths)
        } else {
            val hundredths = floor(clamped * 100.0 + 1e-6) / 100.0
            String.format(Locale.US, "%.2f", hundredths)
        }
        return if (useCommaDecimal) formatted.replace('.', ',') else formatted
    }

    fun formatPercent(
        percent: Double,
        decimalPlaces: Int,
        keepHundredClean: Boolean = false,
        useCommaDecimal: Boolean = false
    ): String {
        return formatNumber(percent, decimalPlaces, keepHundredClean, useCommaDecimal) + "%"
    }

    /**
     * Replaces an integer battery percentage occurrence (like "41%" or "41 %") inside a
     * larger UI string while preserving existing Spannable styles if present.
     */
    fun replaceIntegerPercentInText(
        original: CharSequence,
        intLevel: Int,
        decimalPercentWithSign: String
    ): CharSequence {
        val str = original.toString()
        if (str.contains(decimalPercentWithSign)) return original

        val regex = Regex("(?<![\\d.,])$intLevel(\\s?)%(?!\\d)")
        val match = regex.find(str) ?: return original

        val replacement = if (match.groupValues[1].isNotEmpty()) {
            decimalPercentWithSign.dropLast(1) + match.groupValues[1] + "%"
        } else {
            decimalPercentWithSign
        }

        return if (original is Spanned) {
            SpannableStringBuilder(original).apply {
                replace(match.range.first, match.range.last + 1, replacement)
            }
        } else {
            str.replaceRange(match.range, replacement)
        }
    }

    private fun statusCodeToString(code: Int): String? = when (code) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
        BatteryManager.BATTERY_STATUS_FULL -> "Full"
        else -> null
    }

    /**
     * Reads complete hardware telemetry for the companion app dashboard.
     * Combines Android sticky ACTION_BATTERY_CHANGED + BatteryManager current_now (always
     * available with zero root required) with direct sysfs or root fuel gauge telemetry.
     */
    fun readTelemetry(context: Context): HardwareTelemetry {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val bm = runCatching {
            context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        }.getOrNull()

        val stickyVoltageMv = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val stickyTempC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it > -500 && it < 1500 }?.div(10.0)
        val stickyStatus = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)?.let(::statusCodeToString)
        val stickyLevel = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it in 0..100 }
        val bmCurrentMa = runCatching {
            val uA = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
            if (uA == Int.MIN_VALUE || abs(uA) > 20_000_000) null
            else if (abs(uA) >= 10_000) uA / 1000 else uA
        }.getOrNull()

        val direct = canReadDirectSysfs()
        if (direct) {
            val snap = readSnapshot(context, forceRefresh = true)
            val vMv = readFirstInt("$SYSFS_BATTERY/voltage_now", "$SYSFS_SAMSUNG_RESOLVED/voltage_now")?.let(::normalizeVoltageMv)
                ?: stickyVoltageMv
            val cMa = readFirstInt("$SYSFS_BATTERY/current_now", "$SYSFS_SAMSUNG_RESOLVED/current_now")?.let(::normalizeCurrentMa)
                ?: bmCurrentMa
            val tempC = readFirstInt("$SYSFS_BATTERY/temp", "$SYSFS_SAMSUNG_RESOLVED/temp")?.div(10.0)
                ?: stickyTempC
            val status = readSysfsString("$SYSFS_BATTERY/status")
                ?: readSysfsString("$SYSFS_SAMSUNG_RESOLVED/status")
                ?: stickyStatus
            val watts = if (vMv != null && cMa != null) (vMv * cMa) / 1_000_000.0 else null
            return HardwareTelemetry(
                snapshot = snap,
                voltageMv = vMv,
                currentMa = cMa,
                powerWatts = watts,
                tempCelsius = tempC,
                status = status,
                directSysfsReadable = true
            )
        }

        // Try root fallback if app has root granted, else combine BatteryManager + sticky broadcast
        val rootData = RootHelper.readFuelGaugeViaRoot()
        if (rootData != null) {
            val rawSoc = rootData["raw"]?.toIntOrNull()
            val genRaw = rootData["gen_raw"]?.toIntOrNull()
            val genNode = rootData["gen_node"]?.takeIf { it.isNotBlank() }
            val capMax = rootData["max"]?.toIntOrNull() ?: 978
            val cap = rootData["cap"]?.toIntOrNull() ?: stickyLevel
            val cc = rootData["cc"]?.toLongOrNull()
            val cf = rootData["cf"]?.toLongOrNull() ?: 5_000_000L
            val vMv = rootData["v"]?.toIntOrNull()?.let(::normalizeVoltageMv) ?: stickyVoltageMv
            val cMa = rootData["c"]?.toIntOrNull()?.let(::normalizeCurrentMa) ?: bmCurrentMa
            val temp = rootData["t"]?.toIntOrNull()?.div(10.0) ?: stickyTempC
            val status = rootData["st"]?.takeIf { it.isNotBlank() } ?: stickyStatus

            val snap = when {
                rawSoc != null -> {
                    val scaled = (rawSoc * 10.0 / capMax).coerceIn(0.0, 100.0)
                    BatterySnapshot(
                        percent = scaled,
                        intCapacity = cap ?: floor(scaled).toInt(),
                        rawSoc = rawSoc,
                        capacityMax = capMax,
                        chargeCounterUah = cc,
                        chargeFullUah = cf,
                        source = "max77775 (root)",
                        backend = FuelGaugeBackend.SAMSUNG_MAX77775
                    )
                }
                genRaw != null && genNode != null -> {
                    val scaled = calibrateGenericRawSoc(genRaw, cap) ?: (cap ?: 0).toDouble()
                    BatterySnapshot(
                        percent = scaled,
                        intCapacity = cap ?: floor(scaled).toInt(),
                        rawSoc = genRaw,
                        capacityMax = null,
                        chargeCounterUah = cc,
                        chargeFullUah = cf,
                        source = "$genNode (root)",
                        backend = FuelGaugeBackend.OEM_RAW_SOC
                    )
                }
                else -> readSnapshot(context, forceRefresh = true)
            }
            val watts = if (vMv != null && cMa != null) (vMv * cMa) / 1_000_000.0 else null
            return HardwareTelemetry(
                snapshot = snap,
                voltageMv = vMv,
                currentMa = cMa,
                powerWatts = watts,
                tempCelsius = temp,
                status = status,
                directSysfsReadable = false
            )
        }

        val snap = readSnapshot(context, forceRefresh = true)
        val watts = if (stickyVoltageMv != null && bmCurrentMa != null) {
            (stickyVoltageMv * bmCurrentMa) / 1_000_000.0
        } else {
            null
        }
        return HardwareTelemetry(
            snapshot = snap,
            voltageMv = stickyVoltageMv,
            currentMa = bmCurrentMa,
            powerWatts = watts,
            tempCelsius = stickyTempC,
            status = stickyStatus,
            directSysfsReadable = false
        )
    }
}
