package com.mahanytt.decimalbattery.core

import android.content.Context
import android.content.SharedPreferences
import de.robv.android.xposed.XSharedPreferences
import java.util.concurrent.atomic.AtomicReference

data class DecimalBatterySettings(
    val enabled: Boolean = true,
    val decimalPlaces: Int = 1,
    val statusBarEnabled: Boolean = true,
    val lockScreenEnabled: Boolean = true,
    val aodEnabled: Boolean = true,
    val settingsEnabled: Boolean = true,
    val pillWidthBoostPct: Int = 0,
    val pillTextScalePct: Int = 95,
    val updateIntervalMs: Long = 500L,
    val fallbackCapacityMax: Int = 978,
    val keepHundredClean: Boolean = false,
    val useCommaDecimal: Boolean = false
)

object BatteryConfig {
    const val PACKAGE_NAME = "com.mahanytt.decimalbattery"
    const val PREFS_NAME = "decimal_battery_prefs"
    const val ACTION_SETTINGS_CHANGED = "com.mahanytt.decimalbattery.ACTION_SETTINGS_CHANGED"

    const val KEY_ENABLED = "enabled"
    const val KEY_DECIMAL_PLACES = "decimal_places"
    const val KEY_STATUS_BAR = "status_bar_enabled"
    const val KEY_LOCK_SCREEN = "lock_screen_enabled"
    const val KEY_AOD = "aod_enabled"
    const val KEY_SETTINGS_UI = "settings_enabled"
    const val KEY_PILL_WIDTH_BOOST = "pill_width_boost_pct"
    const val KEY_PILL_TEXT_SCALE = "pill_text_scale_pct"
    const val KEY_UPDATE_INTERVAL = "update_interval_ms"
    const val KEY_CAPACITY_MAX = "fallback_capacity_max"
    const val KEY_KEEP_HUNDRED_CLEAN = "keep_hundred_clean"
    const val KEY_USE_COMMA_DECIMAL = "use_comma_decimal"
    const val KEY_SCHEMA_VERSION = "schema_version"
    const val CURRENT_SCHEMA_VERSION = 3

    @Suppress("DEPRECATION")
    fun getAppPrefs(context: Context): SharedPreferences {
        return try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    fun loadFromPrefs(prefs: SharedPreferences): DecimalBatterySettings {
        val ver = prefs.getInt(KEY_SCHEMA_VERSION, 1)
        val widthBoost = if (ver < CURRENT_SCHEMA_VERSION) 0 else prefs.getInt(KEY_PILL_WIDTH_BOOST, 0)
        val textScale = if (ver < CURRENT_SCHEMA_VERSION) 95 else prefs.getInt(KEY_PILL_TEXT_SCALE, 95)
        val interval = if (ver < CURRENT_SCHEMA_VERSION) 500L else prefs.getLong(KEY_UPDATE_INTERVAL, 500L)
        return DecimalBatterySettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            decimalPlaces = prefs.getInt(KEY_DECIMAL_PLACES, 1).coerceIn(1, 2),
            statusBarEnabled = prefs.getBoolean(KEY_STATUS_BAR, true),
            lockScreenEnabled = prefs.getBoolean(KEY_LOCK_SCREEN, true),
            aodEnabled = prefs.getBoolean(KEY_AOD, true),
            settingsEnabled = prefs.getBoolean(KEY_SETTINGS_UI, true),
            pillWidthBoostPct = widthBoost.coerceIn(-15, 45),
            pillTextScalePct = textScale.coerceIn(75, 105),
            updateIntervalMs = interval.coerceIn(200L, 10000L),
            fallbackCapacityMax = prefs.getInt(KEY_CAPACITY_MAX, 978).coerceIn(800, 1050),
            keepHundredClean = prefs.getBoolean(KEY_KEEP_HUNDRED_CLEAN, false),
            useCommaDecimal = prefs.getBoolean(KEY_USE_COMMA_DECIMAL, false)
        )
    }

    fun saveToPrefs(prefs: SharedPreferences, s: DecimalBatterySettings) {
        prefs.edit()
            .putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            .putBoolean(KEY_ENABLED, s.enabled)
            .putInt(KEY_DECIMAL_PLACES, s.decimalPlaces)
            .putBoolean(KEY_STATUS_BAR, s.statusBarEnabled)
            .putBoolean(KEY_LOCK_SCREEN, s.lockScreenEnabled)
            .putBoolean(KEY_AOD, s.aodEnabled)
            .putBoolean(KEY_SETTINGS_UI, s.settingsEnabled)
            .putInt(KEY_PILL_WIDTH_BOOST, s.pillWidthBoostPct)
            .putInt(KEY_PILL_TEXT_SCALE, s.pillTextScalePct)
            .putLong(KEY_UPDATE_INTERVAL, s.updateIntervalMs)
            .putInt(KEY_CAPACITY_MAX, s.fallbackCapacityMax)
            .putBoolean(KEY_KEEP_HUNDRED_CLEAN, s.keepHundredClean)
            .putBoolean(KEY_USE_COMMA_DECIMAL, s.useCommaDecimal)
            .apply()
    }
}

/**
 * Xposed-side live configuration store backed by XSharedPreferences + instant broadcast overrides.
 */
object XposedConfig {
    private val cached = AtomicReference(DecimalBatterySettings())
    @Volatile
    private var xPrefs: XSharedPreferences? = null
    @Volatile
    private var lastReloadMs: Long = 0L
    @Volatile
    private var loadedOnce: Boolean = false

    fun get(): DecimalBatterySettings {
        val now = System.currentTimeMillis()
        if (now - lastReloadMs > 3000L) {
            reload()
        }
        return cached.get()
    }

    fun reload() {
        lastReloadMs = System.currentTimeMillis()
        try {
            val prefs = xPrefs ?: XSharedPreferences(
                BatteryConfig.PACKAGE_NAME,
                BatteryConfig.PREFS_NAME
            ).also {
                it.makeWorldReadable()
                xPrefs = it
            }
            if (!loadedOnce || prefs.hasFileChanged()) {
                prefs.reload()
                if (prefs.file.canRead()) {
                    cached.set(BatteryConfig.loadFromPrefs(prefs))
                    loadedOnce = true
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun updateInMemory(settings: DecimalBatterySettings) {
        cached.set(settings)
        lastReloadMs = System.currentTimeMillis()
    }
}
