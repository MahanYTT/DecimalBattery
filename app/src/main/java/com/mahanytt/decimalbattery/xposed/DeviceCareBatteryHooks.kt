package com.mahanytt.decimalbattery.xposed

import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig
import java.lang.ref.WeakReference

/**
 * Hooks Samsung Device Care (com.samsung.android.lool) -- the Battery page in One UI Settings.
 */
object DeviceCareBatteryHooks {
    private const val TAG = "DecimalBattery[DeviceCare]"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastProgressViewRef: WeakReference<Any>? = null

    fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        hookBatteryInfoProgressView(cl)
        hookSettingsLibUtils(cl)
    }

    fun onConfigChanged() {
        mainHandler.post {
            val view = lastProgressViewRef?.get() ?: return@post
            applyDecimalToProgressView(view)
        }
    }

    private fun hookBatteryInfoProgressView(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.samsung.android.sm.battery.ui.info.BatteryInfoProgressView",
                cl
            ) ?: return

            XposedBridge.hookAllMethods(cls, "updateBatteryInfoProgressView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    lastProgressViewRef = WeakReference(param.thisObject)
                    applyDecimalToProgressView(param.thisObject)
                    scheduleLiveRefresh(param.thisObject)
                }
            })
            XposedBridge.log("$TAG: Hooked BatteryInfoProgressView")
        }.onFailure {
            XposedBridge.log("$TAG: DeviceCare hook failed: ${it.message}")
        }
    }

    private fun applyDecimalToProgressView(progressView: Any) {
        val cfg = XposedConfig.get()
        if (!cfg.enabled || !cfg.settingsEnabled) return

        runCatching {
            val tv = XposedHelpers.getObjectField(progressView, "mPercentTv") as? TextView ?: return
            val snap = FuelGaugeReader.readSnapshot(
                context = tv.context,
                forceRefresh = true,
                fallbackCapMax = cfg.fallbackCapacityMax
            )
            val decNum = FuelGaugeReader.formatNumber(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
            val current = tv.text

            // Preserve Samsung's Spanned styling (e.g. smaller '%' RelativeSizeSpan)
            if (current is Spanned && current.toString().contains("%")) {
                val str = current.toString()
                val pctIdx = str.indexOf('%')
                val ssb = SpannableStringBuilder(current)
                ssb.replace(0, pctIdx, decNum)
                tv.text = ssb
            } else {
                tv.text = "$decNum%"
            }

            // Update visual progress bar smoothly to exact decimal float
            val pb = XposedHelpers.getObjectField(progressView, "mProgressBar")
            if (pb != null) {
                runCatching {
                    XposedHelpers.callMethod(pb, "setProgress", snap.percent.toFloat())
                }
            }
        }
    }

    private fun scheduleLiveRefresh(progressView: Any) {
        val ref = WeakReference(progressView)
        val tv = runCatching {
            XposedHelpers.getObjectField(progressView, "mPercentTv") as? TextView
        }.getOrNull() ?: return

        val tagKey = 0x5DEC1B01
        if (tv.getTag(tagKey) == true) return
        tv.setTag(tagKey, true)

        val ticker = object : Runnable {
            override fun run() {
                val pv = ref.get() ?: return
                val view = runCatching {
                    XposedHelpers.getObjectField(pv, "mPercentTv") as? TextView
                }.getOrNull() ?: return
                if (!view.isAttachedToWindow) {
                    view.setTag(tagKey, false)
                    return
                }
                applyDecimalToProgressView(pv)
                val interval = XposedConfig.get().updateIntervalMs.coerceIn(1000L, 10000L)
                mainHandler.postDelayed(this, interval)
            }
        }
        mainHandler.postDelayed(ticker, XposedConfig.get().updateIntervalMs.coerceIn(1000L, 10000L))
    }

    private fun hookSettingsLibUtils(cl: ClassLoader) {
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
                        val snap = FuelGaugeReader.readSnapshot(
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        if (level != snap.intCapacity) return
                        val isBatteryCaller = Throwable().stackTrace.take(10).any { frame ->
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
        }
    }
}
