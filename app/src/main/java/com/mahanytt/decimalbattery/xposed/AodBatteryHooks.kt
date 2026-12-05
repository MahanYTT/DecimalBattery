package com.mahanytt.decimalbattery.xposed

import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig
import java.util.Collections
import java.util.WeakHashMap

/**
 * Hooks Samsung Always On Display & Lock Screen bottom charging info views
 * (com.samsung.android.uniform.widget.battery.* in AODService and SystemUI plugin loader).
 */
object AodBatteryHooks {
    private const val TAG = "DecimalBattery[AOD]"
    private val hookedClasses = Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>())

    fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        val baseCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.uniform.widget.battery.a",
            lpparam.classLoader
        )
        if (baseCls != null) {
            hookUniformBatteryBaseClass(baseCls)
        }
        hookChargingInfoView(lpparam.classLoader)
    }

    fun onConfigChanged() {
        // Next AOD / charging info tick reads fresh XposedConfig automatically
    }

    fun hookUniformBatteryBaseClass(baseCls: Class<*>) {
        synchronized(hookedClasses) {
            if (!hookedClasses.add(baseCls)) return
        }
        runCatching {
            // b(int level, boolean ...) formats common_battery_meter_format ("%d%%")
            XposedHelpers.findAndHookMethod(
                baseCls,
                "b",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.aodEnabled) return
                        val res = param.result as? CharSequence ?: return
                        val level = param.args[0] as? Int ?: return
                        val snap = FuelGaugeReader.readSnapshot(
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        val decPct = FuelGaugeReader.formatPercent(
                            snap.percent,
                            cfg.decimalPlaces,
                            cfg.keepHundredClean,
                            cfg.useCommaDecimal
                        )
                        param.result = FuelGaugeReader.replaceIntegerPercentInText(res, level, decPct).toString()
                    }
                }
            )

            // Also guard getBatteryTextView() after d(BatteryData) updates the TextView
            XposedBridge.hookAllMethods(baseCls, "d", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.aodEnabled) return
                    runCatching {
                        val tv = XposedHelpers.callMethod(param.thisObject, "getBatteryTextView") as? TextView ?: return
                        val text = tv.text ?: return
                        val snap = FuelGaugeReader.readSnapshot(
                            context = tv.context,
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        val decPct = FuelGaugeReader.formatPercent(
                            snap.percent,
                            cfg.decimalPlaces,
                            cfg.keepHundredClean,
                            cfg.useCommaDecimal
                        )
                        val replaced = FuelGaugeReader.replaceIntegerPercentInText(text, snap.intCapacity, decPct)
                        if (replaced.toString() != text.toString()) {
                            tv.text = replaced
                        }
                    }
                }
            })

            XposedBridge.log("$TAG: Hooked uniform battery base class (${baseCls.classLoader})")
        }.onFailure {
            XposedBridge.log("$TAG: Uniform battery hook failed: ${it.message}")
        }
    }

    private fun hookChargingInfoView(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.samsung.android.uniform.widget.charginginfo.ChargingInfoView",
                cl
            ) ?: return
            XposedBridge.hookAllMethods(cls, "f", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.aodEnabled) return
                    val snap = FuelGaugeReader.readSnapshot(
                        forceRefresh = false,
                        fallbackCapMax = cfg.fallbackCapacityMax
                    )
                    val decPct = FuelGaugeReader.formatPercent(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
                    for (fieldName in arrayOf("r", "s", "u")) {
                        runCatching {
                            val tv = XposedHelpers.getObjectField(param.thisObject, fieldName) as? TextView ?: return@runCatching
                            val txt = tv.text ?: return@runCatching
                            val updated = FuelGaugeReader.replaceIntegerPercentInText(txt, snap.intCapacity, decPct)
                            if (updated.toString() != txt.toString()) {
                                tv.text = updated
                            }
                        }
                    }
                }
            })
            XposedBridge.log("$TAG: Hooked ChargingInfoView")
        }
    }
}
