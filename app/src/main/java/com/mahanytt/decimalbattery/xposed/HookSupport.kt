package com.mahanytt.decimalbattery.xposed

import android.content.Context
import com.mahanytt.decimalbattery.core.BatterySnapshot
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.percent
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

internal fun DecimalBatterySettings.snapshot(context: Context? = null, fresh: Boolean = false): BatterySnapshot =
    FuelGaugeReader.readSnapshot(context, fresh, fallbackCapacityMax)

internal fun getIntFieldOr(obj: Any, name: String, default: Int): Int =
    runCatching { XposedHelpers.getIntField(obj, name) }.getOrDefault(default)

internal fun getFloatFieldOr(obj: Any, name: String, default: Float): Float =
    runCatching { XposedHelpers.getFloatField(obj, name) }.getOrDefault(default)

internal fun getBooleanFieldOr(obj: Any, name: String, default: Boolean): Boolean =
    runCatching { XposedHelpers.getBooleanField(obj, name) }.getOrDefault(default)

internal fun callBooleanOr(obj: Any, name: String, default: Boolean): Boolean =
    runCatching { XposedHelpers.callMethod(obj, name) as Boolean }.getOrDefault(default)

/** Values attached to objects by identity, dropped once the object is collected. */
internal class WeakIdentityMap<K : Any, V : Any> {
    private class Key<K : Any>(referent: K, queue: ReferenceQueue<K>?) : WeakReference<K>(referent, queue) {
        private val hash = System.identityHashCode(referent)

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            val referent = get() ?: return false
            return other is Key<*> && referent === other.get()
        }
    }

    private val queue = ReferenceQueue<K>()
    private val map = ConcurrentHashMap<Key<K>, V>()

    private fun expunge() {
        while (true) map.remove(queue.poll() ?: return)
    }

    operator fun set(key: K, value: V) {
        expunge()
        map[Key(key, queue)] = value
    }

    operator fun get(key: K): V? {
        expunge()
        return map[Key(key, null)]
    }
}

/**
 * Hooks SettingsLib `Utils.formatPercentage(int)`, limited to calls that come from battery code so
 * unrelated percentages (font size, storage, display zoom) stay untouched.
 */
internal fun hookSettingsLibPercentage(
    cl: ClassLoader,
    tag: String,
    enabled: (DecimalBatterySettings) -> Boolean,
    context: () -> Context? = { null }
) {
    runCatching {
        val utils = XposedHelpers.findClassIfExists("com.android.settingslib.Utils", cl) ?: return
        XposedHelpers.findAndHookMethod(
            utils,
            "formatPercentage",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !enabled(cfg)) return
                    val level = param.args[0] as? Int ?: return
                    if (level !in 0..100) return
                    val snap = cfg.snapshot(context())
                    if (level != snap.intCapacity) return
                    // Walking the stack is the expensive part, so it comes last.
                    val fromBatteryCode = Throwable().stackTrace.asSequence().take(10).any { frame ->
                        BATTERY_CALLERS.any { frame.className.contains(it, ignoreCase = true) }
                    }
                    if (fromBatteryCode) param.result = cfg.percent(snap.percent)
                }
            }
        )
        XposedBridge.log("$tag: Hooked SettingsLib Utils.formatPercentage")
    }
}

private val BATTERY_CALLERS = arrayOf("battery", "fuelgauge", "charging")
