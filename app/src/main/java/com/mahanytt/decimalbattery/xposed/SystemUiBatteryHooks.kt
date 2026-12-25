package com.mahanytt.decimalbattery.xposed

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import com.mahanytt.decimalbattery.core.BatteryFormat
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.number
import com.mahanytt.decimalbattery.core.percent
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Everything battery related inside SystemUI, on One UI 7 / 8 / 8.5 / 9 and AOSP:
 * - status bar and Quick Settings pill: [ComposePillHooks] (One UI 8.5 / 9), [LegacyMeterHooks]
 *   (One UI 7 - 8.5) and [FlexyPixelBatteryBridge] (`dev.flexy.pixelstatusicons`)
 * - classic AOSP BatteryMeterView, charging chip, Now Bar, lock screen text, charging
 *   notification and the AOD plugin, all below
 */
object SystemUiBatteryHooks {
    private const val TAG = "DecimalBattery[SysUI]"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = AtomicBoolean(false)
    private val sampler = LiveSampler(prepare = ::findContext, onChanged = ::postRefresh)

    @Volatile
    private var appContext: Context? = null

    private val aospMeterViews = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    /** Now Bar labels and the text last written to them, so they can tick between stock updates. */
    private val liveLabels = WeakHashMap<TextView, String>()

    fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        // Plugin APKs loaded into SystemUI's process carry neither class.
        val hasBatteryClass = arrayOf("BatteryLayoutState", "BatteryMeterView").any {
            XposedHelpers.findClassIfExists("com.android.systemui.battery.$it", cl) != null
        }
        if (!hasBatteryClass || !initialized.compareAndSet(false, true)) return

        captureAppContext()
        FlexyPixelBatteryBridge.init(cl, { appContext }) { onConfigChanged() }
        val compose = ComposePillHooks.init(cl, { appContext }, ::adoptContext, ::onConfigChanged)
        LegacyMeterHooks.init(cl, { appContext }, ::adoptContext, ::onConfigChanged)
        hookAospBatteryMeterView(cl)
        hookSettingsLibPercentage(cl, TAG, { it.statusBarEnabled }) { appContext }
        hookChargingChip(cl)
        hookChargerNowBar(cl)
        hookKeyguardIndication(cl)
        hookChargingNotification(cl)
        hookAodPluginClassLoading()
        sampler.start()

        XposedBridge.log("$TAG: SystemUI hooks installed (compose=$compose)")
    }

    fun onConfigChanged() = sampler.refreshNow()

    // --- App context --------------------------------------------------------------------------

    private fun captureAppContext() {
        runCatching {
            XposedHelpers.findAndHookMethod(Application::class.java, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    adoptContext(param.thisObject as? Context)
                }
            })
        }
    }

    private fun adoptContext(context: Context?) {
        if (context == null || appContext != null) return
        appContext = context
        FlexyPixelBatteryBridge.updateAppContext(context)
        DecimalBatteryEntry.ensureReceiverRegistered(context) { onConfigChanged() }
    }

    private fun findContext(): Context? {
        if (appContext == null) runCatching {
            adoptContext(
                Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
            )
        }
        return appContext
    }

    // --- Refreshing ---------------------------------------------------------------------------

    private fun postRefresh(relayout: Boolean) {
        mainHandler.post {
            ComposePillHooks.refresh(relayout)
            LegacyMeterHooks.refresh(relayout)
            synchronized(aospMeterViews) {
                for (view in aospMeterViews) runCatching { XposedHelpers.callMethod(view, "updatePercentText") }
            }
            refreshLiveLabels()
        }
    }

    private fun refreshLiveLabels() {
        val cfg = XposedConfig.get()
        if (!cfg.enabled || !cfg.lockScreenEnabled) return
        for ((label, written) in liveLabels.entries.toList()) {
            // Anything else in there means SystemUI has moved on to a different text.
            if (label.isShown && label.text?.toString() == written) writeLiveLabel(label, cfg)
        }
    }

    private fun writeLiveLabel(label: TextView, cfg: DecimalBatterySettings) {
        val number = cfg.number(cfg.snapshot(label.context).percent)
        val text = if (label.text?.contains('%') == true) "$number%" else number
        label.text = text
        liveLabels[label] = text
    }

    // --- Classic AOSP / Pixel / LineageOS BatteryMeterView --------------------------------------

    private fun hookAospBatteryMeterView(cl: ClassLoader) {
        runCatching {
            val meterViewCls = XposedHelpers.findClassIfExists("com.android.systemui.battery.BatteryMeterView", cl)
                ?: return
            if (XposedHelpers.findFieldIfExists(meterViewCls, "mBatteryPercentView") == null) return

            XposedBridge.hookAllConstructors(meterViewCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    synchronized(aospMeterViews) { aospMeterViews.add(param.thisObject) }
                }
            })
            XposedBridge.hookAllMethods(meterViewCls, "updatePercentText", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.statusBarEnabled) return
                    val label = runCatching {
                        XposedHelpers.getObjectField(param.thisObject, "mBatteryPercentView") as? TextView
                    }.getOrNull() ?: return
                    val current = label.text?.toString()?.ifBlank { null } ?: return
                    val snap = cfg.snapshot(label.context)
                    label.text = if (current.trim().all(Char::isDigit)) {
                        cfg.number(snap.percent)
                    } else {
                        BatteryFormat.replaceIntegerPercent(current, snap.intCapacity, cfg.percent(snap.percent))
                    }
                }
            })
            XposedBridge.log("$TAG: Hooked AOSP classic BatteryMeterView.updatePercentText")
        }
    }

    // --- Status bar charging chip ---------------------------------------------------------------

    private fun hookChargingChip(cl: ClassLoader) {
        runCatching {
            val chipCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.events.SamsungBatteryStatusChip", cl
            ) ?: return
            XposedBridge.hookAllMethods(chipCls, "setBatteryLevel", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    val label = XposedHelpers.getObjectField(param.thisObject, "batteryLevelText") as? TextView ?: return
                    val number = cfg.number(cfg.snapshot(label.context).percent)
                    label.text = if (label.text?.contains('%') == true) "$number%" else number
                }
            })
            XposedBridge.log("$TAG: Hooked SamsungBatteryStatusChip")
        }
    }

    // --- Lock screen Now Bar ----------------------------------------------------------------------

    private fun hookChargerNowBar(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists("com.android.systemui.power.view.ChargerNowBarView", cl) ?: return
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    runCatching {
                        val holder = XposedHelpers.getObjectField(param.thisObject, "batteryLevel\$delegate")
                        val label = XposedHelpers.callMethod(holder, "getValue") as? TextView ?: return
                        val current = label.text?.toString() ?: return
                        if (current.isBlank() || current.contains('.') || current.contains(',')) return
                        writeLiveLabel(label, cfg)
                    }
                }
            }
            for (method in cls.declaredMethods) {
                if (arrayOf("BatteryLevel", "Charging", "Update").any { method.name.contains(it, ignoreCase = true) }) {
                    XposedBridge.hookMethod(method, hook)
                }
            }
            XposedBridge.log("$TAG: Hooked ChargerNowBarView")
        }
    }

    // --- Lock screen charging text ----------------------------------------------------------------

    private fun hookKeyguardIndication(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.KeyguardIndicationController", cl
            ) ?: return
            XposedBridge.hookAllMethods(cls, "computePowerChargingStringIndication", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    val text = param.result as? CharSequence ?: return
                    val snap = cfg.snapshot(appContext)
                    val level = getIntFieldOr(param.thisObject, "mBatteryLevel", snap.intCapacity)
                    param.result =
                        BatteryFormat.replaceIntegerPercent(text, level, cfg.percent(snap.percent)).toString()
                }
            })
            XposedBridge.log("$TAG: Hooked KeyguardIndicationController")
        }
    }

    // --- Charging notification ----------------------------------------------------------------------

    private fun hookChargingNotification(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.power.feature.charginginfo.ChargingNotificationTextFormatter", cl
            ) ?: return
            XposedBridge.hookAllMethods(cls, "getContentText", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    val text = param.result as? CharSequence ?: return
                    val snap = cfg.snapshot(appContext)
                    param.result = BatteryFormat
                        .replaceIntegerPercent(text, snap.intCapacity, cfg.percent(snap.percent))
                        .toString()
                }
            })
            XposedBridge.log("$TAG: Hooked ChargingNotificationTextFormatter")
        }
    }

    // --- AOD plugin loaded into SystemUI --------------------------------------------------------------

    private fun hookAodPluginClassLoading() {
        val hookedLoaders = Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
        runCatching {
            XposedHelpers.findAndHookMethod(
                ClassLoader::class.java,
                "loadClass",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val name = param.args[0] as? String ?: return
                        if (name != "com.samsung.android.uniform.widget.battery.a") return
                        val cls = param.result as? Class<*> ?: return
                        val loader = cls.classLoader ?: return
                        synchronized(hookedLoaders) {
                            if (!hookedLoaders.add(loader)) return
                        }
                        AodBatteryHooks.hookUniformBatteryBaseClass(cls)
                    }
                }
            )
        }
    }
}
