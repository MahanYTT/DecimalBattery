package com.mahanytt.decimalbattery.xposed

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig

/**
 * Hooks Settings (com.android.settings):
 * - Samsung One UI: About Phone -> Battery Information (BatteryLevelPreferenceController)
 * - AOSP / Pixel Settings: BatteryInfo & SettingsLib Utils.formatPercentage
 */
object SettingsBatteryHooks {
    private const val TAG = "DecimalBattery[Settings]"

    fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader

        // 1. Samsung Settings -> About Phone -> Battery Information -> Battery level
        runCatching {
            val ctrlCls = XposedHelpers.findClassIfExists(
                "com.samsung.android.settings.deviceinfo.batteryinfo.BatteryLevelPreferenceController",
                cl
            )
            if (ctrlCls != null) {
                XposedHelpers.findAndHookMethod(
                    ctrlCls,
                    "formatBatteryPercentage",
                    Long::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val cfg = XposedConfig.get()
                            if (!cfg.enabled || !cfg.settingsEnabled) return
                            val rawArg = param.args[0] as? Long ?: return
                            if (rawArg !in 0L..100L) return
                            val snap = FuelGaugeReader.readSnapshot(
                                forceRefresh = true,
                                fallbackCapMax = cfg.fallbackCapacityMax
                            )
                            param.result = FuelGaugeReader.formatPercent(
                                snap.percent,
                                cfg.decimalPlaces,
                                cfg.keepHundredClean,
                                cfg.useCommaDecimal
                            )
                        }
                    }
                )
                XposedBridge.log("$TAG: Hooked BatteryLevelPreferenceController")
            }
        }.onFailure {
            XposedBridge.log("$TAG: BatteryLevelPreferenceController hook failed: ${it.message}")
        }

        // 2. AOSP / Pixel Settings -> Battery (BatteryInfo.batteryPercentString)
        runCatching {
            val infoCls = XposedHelpers.findClassIfExists(
                "com.android.settings.fuelgauge.BatteryInfo",
                cl
            )
            if (infoCls != null && XposedHelpers.findFieldIfExists(infoCls, "batteryPercentString") != null) {
                for (methodName in arrayOf("getBatteryInfo", "parse")) {
                    XposedBridge.hookAllMethods(infoCls, methodName, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val cfg = XposedConfig.get()
                            if (!cfg.enabled || !cfg.settingsEnabled) return
                            val info = param.result ?: return
                            val cur = runCatching {
                                XposedHelpers.getObjectField(info, "batteryPercentString") as? CharSequence
                            }.getOrNull() ?: return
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
                            val replaced = FuelGaugeReader.replaceIntegerPercentInText(cur, snap.intCapacity, decPct)
                            if (replaced.toString() != cur.toString()) {
                                XposedHelpers.setObjectField(info, "batteryPercentString", replaced.toString())
                            }
                        }
                    })
                }
                XposedBridge.log("$TAG: Hooked AOSP BatteryInfo")
            }
        }

        // 3. SettingsLib Utils.formatPercentage(int) -- scoped to battery callers so unrelated
        //    settings percentages (e.g. font size / display zoom / storage) stay untouched.
        runCatching {
            val utilsCls = XposedHelpers.findClassIfExists("com.android.settingslib.Utils", cl) ?: return
            XposedHelpers.findAndHookMethod(
                utilsCls,
                "formatPercentage",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.settingsEnabled) return
                        val level = param.args[0] as? Int ?: return
                        if (level !in 0..100) return

                        val snap = FuelGaugeReader.readSnapshot(
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        if (level != snap.intCapacity) return

                        val stack = Throwable().stackTrace
                        val isBatteryCaller = stack.take(10).any { frame ->
                            val cn = frame.className.lowercase()
                            cn.contains("battery") || cn.contains("fuelgauge") || cn.contains("charging")
                        }
                        if (isBatteryCaller) {
                            param.result = FuelGaugeReader.formatPercent(
                                snap.percent,
                                cfg.decimalPlaces,
                                cfg.keepHundredClean,
                                cfg.useCommaDecimal
                            )
                        }
                    }
                }
            )
            XposedBridge.log("$TAG: Hooked SettingsLib Utils.formatPercentage")
        }
    }

    fun onConfigChanged() {
        // Fresh settings picked up on next preference refresh
    }
}
