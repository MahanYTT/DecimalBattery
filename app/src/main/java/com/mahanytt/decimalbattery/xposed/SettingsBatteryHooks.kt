package com.mahanytt.decimalbattery.xposed

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.BatteryFormat
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.percent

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
                            val snap = cfg.snapshot(fresh = true)
                            param.result = cfg.percent(snap.percent)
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
                            val snap = cfg.snapshot()
                            val decPct = cfg.percent(snap.percent)
                            val replaced = BatteryFormat.replaceIntegerPercent(cur, snap.intCapacity, decPct)
                            if (replaced.toString() != cur.toString()) {
                                XposedHelpers.setObjectField(info, "batteryPercentString", replaced.toString())
                            }
                        }
                    })
                }
                XposedBridge.log("$TAG: Hooked AOSP BatteryInfo")
            }
        }

        // 3. SettingsLib Utils.formatPercentage(int), used by the AOSP battery screens
        hookSettingsLibPercentage(cl, TAG, { it.settingsEnabled })
    }

    fun onConfigChanged() {
        // Fresh settings picked up on next preference refresh
    }
}
