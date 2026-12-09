package com.mahanytt.decimalbattery.xposed

import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.BatteryConfig
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.XposedConfig
import java.util.concurrent.atomic.AtomicBoolean

class DecimalBatteryEntry : IXposedHookLoadPackage {

    companion object {
        private val receiverRegistered = AtomicBoolean(false)

        fun ensureReceiverRegistered(context: Context?, onUpdated: () -> Unit) {
            val appCtx = context?.applicationContext ?: context ?: return
            if (!receiverRegistered.compareAndSet(false, true)) return
            runCatching {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        if (intent?.action != BatteryConfig.ACTION_SETTINGS_CHANGED) return
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            if (getSentFromPackage() != BatteryConfig.PACKAGE_NAME) return
                        }
                        val cur = XposedConfig.get()
                        val updated = DecimalBatterySettings(
                            enabled = intent.getBooleanExtra(BatteryConfig.KEY_ENABLED, cur.enabled),
                            decimalPlaces = intent.getIntExtra(BatteryConfig.KEY_DECIMAL_PLACES, cur.decimalPlaces).coerceIn(1, 2),
                            statusBarEnabled = intent.getBooleanExtra(BatteryConfig.KEY_STATUS_BAR, cur.statusBarEnabled),
                            lockScreenEnabled = intent.getBooleanExtra(BatteryConfig.KEY_LOCK_SCREEN, cur.lockScreenEnabled),
                            aodEnabled = intent.getBooleanExtra(BatteryConfig.KEY_AOD, cur.aodEnabled),
                            settingsEnabled = intent.getBooleanExtra(BatteryConfig.KEY_SETTINGS_UI, cur.settingsEnabled),
                            pillWidthBoostPct = intent.getIntExtra(BatteryConfig.KEY_PILL_WIDTH_BOOST, cur.pillWidthBoostPct).coerceIn(-15, 45),
                            pillTextScalePct = intent.getIntExtra(BatteryConfig.KEY_PILL_TEXT_SCALE, cur.pillTextScalePct).coerceIn(75, 105),
                            updateIntervalMs = intent.getLongExtra(BatteryConfig.KEY_UPDATE_INTERVAL, cur.updateIntervalMs).coerceIn(200L, 10000L),
                            fallbackCapacityMax = intent.getIntExtra(BatteryConfig.KEY_CAPACITY_MAX, cur.fallbackCapacityMax).coerceIn(800, 1050),
                            keepHundredClean = intent.getBooleanExtra(BatteryConfig.KEY_KEEP_HUNDRED_CLEAN, cur.keepHundredClean),
                            useCommaDecimal = intent.getBooleanExtra(BatteryConfig.KEY_USE_COMMA_DECIMAL, cur.useCommaDecimal)
                        )
                        XposedConfig.updateInMemory(updated)
                        onUpdated()
                    }
                }
                val filter = IntentFilter(BatteryConfig.ACTION_SETTINGS_CHANGED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    appCtx.registerReceiver(receiver, filter)
                }
                XposedBridge.log("DecimalBattery: Live config receiver registered in ${appCtx.packageName}")
            }.onFailure {
                receiverRegistered.set(false)
                XposedBridge.log("DecimalBattery: Receiver registration failed: ${it.message}")
            }
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            BatteryConfig.PACKAGE_NAME -> hookSelf(lpparam)
            "com.android.systemui" -> {
                if (!lpparam.isFirstApplication) return
                XposedConfig.reload()
                registerLiveConfigReceiver { SystemUiBatteryHooks.onConfigChanged() }
                SystemUiBatteryHooks.init(lpparam)
            }
            "com.samsung.android.app.aodservice" -> {
                XposedConfig.reload()
                registerLiveConfigReceiver { AodBatteryHooks.onConfigChanged() }
                AodBatteryHooks.init(lpparam)
            }
            "com.samsung.android.lool" -> {
                XposedConfig.reload()
                registerLiveConfigReceiver { DeviceCareBatteryHooks.onConfigChanged() }
                DeviceCareBatteryHooks.init(lpparam)
            }
            "com.android.settings" -> {
                XposedConfig.reload()
                registerLiveConfigReceiver { SettingsBatteryHooks.onConfigChanged() }
                SettingsBatteryHooks.init(lpparam)
            }
        }
    }

    private fun hookSelf(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.mahanytt.decimalbattery.core.ModuleStatus",
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        }.onFailure {
            XposedBridge.log("DecimalBattery: self hook failed: $it")
        }
    }

    private fun registerLiveConfigReceiver(onUpdated: () -> Unit) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                Instrumentation::class.java,
                "callApplicationOnCreate",
                Application::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.args[0] as? Application ?: return
                        ensureReceiverRegistered(app, onUpdated)
                    }
                }
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        ensureReceiverRegistered(app, onUpdated)
                    }
                }
            )
        }
    }
}
