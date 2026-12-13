package com.mahanytt.decimalbattery.xposed

import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Samsung One UI 7 / 8 / 8.5 / 9 + AOSP SystemUI battery hooks:
 * 1. Compose Status Bar & QS Shade Header Pill (BatteryLayoutState + SamsungBatteryComposeViewKt)
 * 2. Legacy / AOD SamsungBatteryMeterDrawable + BatteryMeterView (One UI 7 / 8 / 8.5 / QS / AOD)
 * 3. Flexy Pixel / iOS 27 Status Icons compatibility (`dev.flexy.pixelstatusicons`)
 * 4. Status Bar Charging Popup Chip (SamsungBatteryStatusChip)
 * 5. Lock Screen Now Bar Charging View (ChargerNowBarView)
 * 6. Lock Screen Charging Indication Text (KeyguardIndicationController)
 * 7. Charging Notification (ChargingNotificationTextFormatter)
 * 8. Dynamically loaded AOD uniform battery plugin views
 */
object SystemUiBatteryHooks {
    private const val TAG = "DecimalBattery[SysUI]"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = AtomicBoolean(false)
    private val tickerStarted = AtomicBoolean(false)
    private val lastHundredths = AtomicInteger(-1)
    private val lastLayoutSig = AtomicInteger(-1)
    private val configVersion = AtomicInteger(0)

    @Volatile
    private var appContext: Context? = null

    // Weak set of live ComposeView instances (status bar + QS shade header + keyguard)
    private val composeViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    // Weak set of Samsung legacy BatteryMeterView instances for live resize + invalidation
    private val legacyMeterViews = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    // Weak set of classic AOSP BatteryMeterView instances for non-Samsung / One UI <=6 ROMs
    private val aospMeterViews = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    // Compose Snapshot MutableState<Int> created inside SystemUI's classloader:
    // - composeTickState triggers ultra-cheap Canvas redraws on every 0.01%/0.1% tick
    // - composeLayoutState triggers full BatteryLayoutState recomposition when settings change
    @Volatile
    private var composeTickState: Any? = null
    @Volatile
    private var composeLayoutState: Any? = null
    @Volatile
    private var composeStateGetValue: Method? = null
    @Volatile
    private var composeStateSetValue: Method? = null
    @Volatile
    private var snapshotCompanion: Any? = null
    @Volatile
    private var snapshotSendApplyNotifications: Method? = null

    private val measureTypeface: Typeface by lazy {
        runCatching {
            val base = Typeface.create("sec", Typeface.NORMAL)
            Typeface.create(base, 600, false)
        }.getOrElse {
            Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    // Weak set of legacy SamsungBatteryMeterDrawable instances for live invalidation
    private val legacyDrawables = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    // Original SamsungBatteryMeterDrawable.fontSize recorded at construction before any scaling
    private val originalLegacyBaseFont = WeakIdentityMap<Any, Float>()

    // Stock Samsung BatteryLayoutState metrics keyed weakly by instance so live slider/format
    // updates can recompute exact pill geometry even when Compose remember(...) caches state.
    private data class OriginalLayoutMetrics(
        val displayLevel: Int,
        val shouldShowIcon: Boolean,
        val shouldShowText: Boolean,
        val shouldShowWarning: Boolean,
        val shouldShowBg: Boolean,
        val isRtl: Boolean,
        val width: Int,
        val height: Int,
        val iconWidth: Int,
        val fontSize: Float,
        val iconOffsetX: Int,
        val textOffsetX: Int,
        val textBaselineY: Float
    )

    private class WeakKey<K : Any>(
        referent: K,
        queue: ReferenceQueue<K>?
    ) : WeakReference<K>(referent, queue) {
        private val hash: Int = System.identityHashCode(referent)

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is WeakKey<*>) return false
            val cur = get() ?: return false
            return cur === other.get()
        }
    }

    private class WeakIdentityMap<K : Any, V : Any> {
        private val queue = ReferenceQueue<K>()
        private val map = ConcurrentHashMap<WeakKey<K>, V>()

        private fun expunge() {
            while (true) {
                val ref = queue.poll() ?: break
                map.remove(ref)
            }
        }

        fun put(key: K, value: V) {
            expunge()
            map[WeakKey(key, queue)] = value
        }

        fun get(key: K): V? {
            expunge()
            return map[WeakKey(key, null)]
        }
    }

    private val originalMetrics = WeakIdentityMap<Any, OriginalLayoutMetrics>()

    // ThreadLocal markers active during SamsungBatteryMeterDrawable.draw(Canvas) & Compose lambda draw
    private val activeLegacyDrawable = ThreadLocal<Any?>()
    private val activeLegacyDecimalText = ThreadLocal<String?>()
    private val savedPaintSize = ThreadLocal<Float?>()
    private val savedCanvasPaintSize = ThreadLocal<Float?>()
    private val legacyCanvasHooked = AtomicBoolean(false)
    private val legacyEnteredStock = ThreadLocal<Boolean?>()
    private val composeEnteredStock = ThreadLocal<Boolean?>()

    private fun getIntFieldOr(obj: Any, name: String, default: Int): Int {
        return runCatching { XposedHelpers.getIntField(obj, name) }.getOrDefault(default)
    }

    private fun getFloatFieldOr(obj: Any, name: String, default: Float): Float {
        return runCatching { XposedHelpers.getFloatField(obj, name) }.getOrDefault(default)
    }

    private fun getBooleanFieldOr(obj: Any, name: String, default: Boolean): Boolean {
        return runCatching { XposedHelpers.getBooleanField(obj, name) }.getOrDefault(default)
    }

    fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        val cl = lpparam.classLoader
        // Ignore secondary plugin APKs loaded into SystemUI's UID
        val hasComposeBattery = XposedHelpers.findClassIfExists("com.android.systemui.battery.BatteryLayoutState", cl) != null
        val isClassicSystemUi = XposedHelpers.findClassIfExists("com.android.systemui.battery.BatteryMeterView", cl) != null
        if (!hasComposeBattery && !isClassicSystemUi) {
            return
        }
        if (!initialized.compareAndSet(false, true)) return

        captureAppContext(cl)
        FlexyPixelBatteryBridge.init(cl, { appContext }) { onConfigChanged() }
        if (hasComposeBattery) {
            initComposeTickState(cl)
            hookComposeBatteryBinder(cl)
            hookComposeBatteryLayout(cl)
            hookComposeMeasurePolicy(cl)
            hookComposeBatteryViewAndCanvas(cl)
        }
        hookLegacyBatteryDrawable(cl)
        hookAospClassicBatteryMeterView(cl)
        hookSettingsLibUtils(cl)
        hookStatusBarChargingChip(cl)
        hookChargerNowBarView(cl)
        hookKeyguardIndication(cl)
        hookChargingNotification(cl)
        hookAodPluginClassLoading()

        // Start live ticker immediately (don't depend solely on Application.onCreate)
        startLiveTicker()

        XposedBridge.log("$TAG: SystemUI hooks installed (compose=$hasComposeBattery)")
    }

    fun onConfigChanged() {
        configVersion.incrementAndGet()
        mainHandler.post {
            triggerUiRefresh(force = true)
        }
    }

    private fun captureAppContext(cl: ClassLoader) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val ctx = param.thisObject as? Context ?: return
                        appContext = ctx
                        FlexyPixelBatteryBridge.updateAppContext(ctx)
                        startLiveTicker()
                    }
                }
            )
        }
    }

    private fun initComposeTickState(cl: ClassLoader) {
        runCatching {
            val snapshotStateKt = XposedHelpers.findClass(
                "androidx.compose.runtime.SnapshotStateKt",
                cl
            )
            val policy = XposedHelpers.callStaticMethod(snapshotStateKt, "structuralEqualityPolicy")
            val state = XposedHelpers.callStaticMethod(
                snapshotStateKt,
                "mutableStateOf",
                0,
                policy
            )
            val layoutState = XposedHelpers.callStaticMethod(
                snapshotStateKt,
                "mutableStateOf",
                0,
                policy
            )
            val stateIface = XposedHelpers.findClass("androidx.compose.runtime.State", cl)
            val mutableStateIface = XposedHelpers.findClass("androidx.compose.runtime.MutableState", cl)
            composeStateGetValue = stateIface.getMethod("getValue")
            composeStateSetValue = mutableStateIface.getMethod("setValue", Any::class.java)
            composeTickState = state
            composeLayoutState = layoutState

            // Locate Snapshot.Companion.sendApplyNotifications() so our MutableState updates
            // immediately flush to Compose's next 120Hz VSync frame (<8ms latency)!
            runCatching {
                val snapshotCls = XposedHelpers.findClass(
                    "androidx.compose.runtime.snapshots.Snapshot",
                    cl
                )
                val comp = XposedHelpers.getStaticObjectField(snapshotCls, "Companion")
                val sendMethod = comp.javaClass.getMethod("sendApplyNotifications")
                snapshotCompanion = comp
                snapshotSendApplyNotifications = sendMethod
                XposedBridge.log("$TAG: Snapshot.sendApplyNotifications hooked")
            }

            XposedBridge.log("$TAG: Compose tick & layout states initialized")
        }.onFailure {
            XposedBridge.log("$TAG: Compose tick state unavailable: ${it.message}")
        }
    }

    private fun readComposeTick() {
        try {
            val st = composeTickState ?: return
            composeStateGetValue?.invoke(st)
        } catch (_: Throwable) {
        }
    }

    private fun readComposeLayoutTick() {
        try {
            val st = composeLayoutState ?: return
            composeStateGetValue?.invoke(st)
        } catch (_: Throwable) {
        }
    }

    private fun hookComposeBatteryBinder(cl: ClassLoader) {
        runCatching {
            val binderCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.SamsungBatteryViewBinder",
                cl
            ) ?: return
            XposedBridge.hookAllMethods(binderCls, "bind", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.args.firstOrNull() as? View ?: return
                    if (appContext == null) {
                        appContext = view.context?.applicationContext
                    }
                    DecimalBatteryEntry.ensureReceiverRegistered(appContext) { onConfigChanged() }
                    synchronized(composeViews) {
                        composeViews.add(view)
                    }
                    startLiveTicker()
                }
            })
            XposedBridge.log("$TAG: Hooked SamsungBatteryViewBinder.bind")
        }
    }

    private fun startLiveTicker() {
        if (!tickerStarted.compareAndSet(false, true)) return
        XposedBridge.log("$TAG: Live fuel gauge ticker started")
        val runnable = object : Runnable {
            override fun run() {
                val cfg = XposedConfig.get()
                try {
                    if (cfg.enabled) {
                        if (appContext == null) {
                            runCatching {
                                val atCls = Class.forName("android.app.ActivityThread")
                                appContext = atCls.getMethod("currentApplication").invoke(null) as? Context
                                FlexyPixelBatteryBridge.updateAppContext(appContext)
                            }
                        }
                        if (appContext != null) {
                            DecimalBatteryEntry.ensureReceiverRegistered(appContext) { onConfigChanged() }
                        }
                        val pm = appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        val interactive = pm?.isInteractive ?: true
                        if (interactive) {
                            triggerUiRefresh(force = false)
                        }
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: ticker error: ${t.message}")
                }
                mainHandler.postDelayed(this, cfg.updateIntervalMs.coerceIn(200L, 10000L))
            }
        }
        mainHandler.postDelayed(runnable, 500L)
    }

    private fun invalidateComposeTree(v: View) {
        v.invalidate()
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                invalidateComposeTree(v.getChildAt(i))
            }
        }
    }

    private fun triggerUiRefresh(force: Boolean) {
        val cfg = XposedConfig.get()
        val snap = FuelGaugeReader.readSnapshot(
            context = appContext,
            forceRefresh = true,
            fallbackCapMax = cfg.fallbackCapacityMax
        )
        val hundredths = FuelGaugeReader.toHundredths(snap.percent)
        val formattedLen = FuelGaugeReader.formatNumber(
            snap.percent,
            cfg.decimalPlaces,
            cfg.keepHundredClean,
            cfg.useCommaDecimal
        ).length
        val layoutSig = (if (cfg.enabled) 1 else 0) or
            ((if (cfg.statusBarEnabled) 1 else 0) shl 1) or
            (cfg.decimalPlaces shl 2) or
            ((cfg.pillWidthBoostPct + 20) shl 5) or
            (cfg.pillTextScalePct shl 12) or
            ((if (cfg.keepHundredClean) 1 else 0) shl 20) or
            ((if (cfg.useCommaDecimal) 1 else 0) shl 21) or
            (formattedLen shl 22)
        val layoutChanged = lastLayoutSig.getAndSet(layoutSig) != layoutSig

        val tickKey = (hundredths shl 6) xor (layoutSig and 0x3F) xor (configVersion.get() shl 20)
        val prev = lastHundredths.getAndSet(tickKey)
        if (!force && !layoutChanged && prev == tickKey) return

        // 1. Trigger Compose draw/recomposition cleanly via MutableState + immediate Snapshot flush!
        try {
            val st = composeTickState
            if (st != null) {
                composeStateSetValue?.invoke(st, tickKey)
            }
            if (force || layoutChanged) {
                val lst = composeLayoutState
                if (lst != null) {
                    composeStateSetValue?.invoke(lst, layoutSig xor configVersion.incrementAndGet())
                }
            }
            val comp = snapshotCompanion
            if (comp != null) {
                snapshotSendApplyNotifications?.invoke(comp)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: compose tick error: ${t.message}")
        }

        // 2. Also invalidate (and requestLayout on geometry changes) live ComposeView instances directly
        synchronized(composeViews) {
            for (v in composeViews) {
                runCatching {
                    if (force || layoutChanged) {
                        v.requestLayout()
                        (v.parent as? View)?.requestLayout()
                    }
                    invalidateComposeTree(v)
                }
            }
        }

        // 3. Invalidate (and resize on geometry/length changes) live legacy SamsungBatteryMeterDrawable instances
        val flexyActive = FlexyPixelBatteryBridge.isFlexyActive()
        synchronized(legacyDrawables) {
            for (drawable in legacyDrawables) {
                try {
                    if (!flexyActive && (force || layoutChanged)) {
                        XposedHelpers.callMethod(drawable, "resizeDrawable")
                    }
                    XposedHelpers.callMethod(drawable, "postInvalidate")
                    (drawable as? Drawable)?.callback?.let { cb ->
                        if (cb is View) {
                            if (force || layoutChanged) {
                                cb.requestLayout()
                            }
                            cb.invalidate()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        // 4. Sync and invalidate live Samsung BatteryMeterView containers (One UI 7 / 8 / 8.5 + Flexy)
        synchronized(legacyMeterViews) {
            for (view in legacyMeterViews) {
                runCatching {
                    if (force || layoutChanged) {
                        val scaled = runCatching {
                            XposedHelpers.callMethod(view, "scaleBatteryMeterViewsLegacy")
                            true
                        }.getOrDefault(false)
                        if (!scaled) {
                            runCatching { XposedHelpers.callMethod(view, "scaleBatteryMeterViews") }
                        }
                        (view as? View)?.requestLayout()
                    }
                    runCatching {
                        (XposedHelpers.getObjectField(view, "mBatteryIconView") as? View)?.invalidate()
                    }
                    (view as? View)?.invalidate()
                }
            }
        }

        // 5. Refresh classic AOSP BatteryMeterView percent views
        synchronized(aospMeterViews) {
            for (view in aospMeterViews) {
                runCatching { XposedHelpers.callMethod(view, "updatePercentText") }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. One UI 9 Compose Battery Pill: BatteryLayoutState + SamsungBatteryComposeView
    // -------------------------------------------------------------------------

    private fun applyGeometryToLayoutState(
        layoutState: Any,
        orig: OriginalLayoutMetrics,
        cfg: com.mahanytt.decimalbattery.core.DecimalBatterySettings
    ) {
        if (!cfg.enabled || !cfg.statusBarEnabled || !orig.shouldShowText || orig.shouldShowWarning) {
            XposedHelpers.setIntField(layoutState, "totalWidthPx", orig.width)
            XposedHelpers.setFloatField(layoutState, "textFontSizePx", orig.fontSize)
            XposedHelpers.setIntField(layoutState, "iconOffsetX", orig.iconOffsetX)
            XposedHelpers.setIntField(layoutState, "textOffsetX", orig.textOffsetX)
            XposedHelpers.setFloatField(layoutState, "textBaselineY", orig.textBaselineY)
            return
        }

        val newFontSize = orig.fontSize * (cfg.pillTextScalePct / 100f)
        val dot = if (cfg.useCommaDecimal) "," else "."
        val template = when {
            orig.displayLevel >= 100 && cfg.keepHundredClean -> "100"
            orig.displayLevel >= 100 -> if (cfg.decimalPlaces >= 2) "100${dot}00" else "100${dot}0"
            orig.displayLevel < 10 -> if (cfg.decimalPlaces >= 2) "8${dot}88" else "8${dot}8"
            else -> if (cfg.decimalPlaces >= 2) "88${dot}88" else "88${dot}8"
        }

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = measureTypeface
            textSize = newFontSize
        }
        val textW = measurePaint.measureText(template)
        val bounds = Rect()
        measurePaint.getTextBounds(template, 0, template.length, bounds)
        val centeredBaselineY = (orig.height / 2f) - bounds.exactCenterY()

        val h = orig.height.toFloat()
        val pctBoost = cfg.pillWidthBoostPct / 100f

        var newWidth = orig.width
        var newIconOffsetX = orig.iconOffsetX
        var newTextOffsetX = orig.textOffsetX

        if (orig.shouldShowBg) {
            if (orig.shouldShowIcon && orig.iconWidth > 0) {
                val leftPad = orig.iconOffsetX.coerceIn(
                    (h * 0.14f).roundToInt(),
                    (h * 0.26f).roundToInt()
                )
                val boltGap = (h * 0.13f).roundToInt().coerceAtLeast(4)
                val rightPad = (h * 0.20f).roundToInt().coerceAtLeast(leftPad)
                val baseNeededW = leftPad + orig.iconWidth + boltGap + textW + rightPad
                val deltaPx = (baseNeededW * pctBoost).roundToInt()

                val effLeft = (leftPad + deltaPx * 0.42f).roundToInt().coerceAtLeast(4)
                val effGap = (boltGap + deltaPx * 0.16f).roundToInt().coerceAtLeast(3)
                val effRight = (rightPad + deltaPx * 0.42f).roundToInt().coerceAtLeast(5)
                val minSafeW = (effLeft + orig.iconWidth + effGap + textW + effRight).roundToInt()
                newWidth = (baseNeededW + deltaPx).roundToInt().coerceAtLeast(minSafeW)

                if (!orig.isRtl) {
                    newIconOffsetX = effLeft
                    val textZoneStart = effLeft + orig.iconWidth + effGap
                    val textZoneEnd = newWidth - effRight
                    newTextOffsetX = (textZoneStart + textZoneEnd) / 2
                } else {
                    val iconX = newWidth - effLeft - orig.iconWidth
                    newIconOffsetX = iconX
                    val textZoneStart = effRight
                    val textZoneEnd = iconX - effGap
                    newTextOffsetX = (textZoneStart + textZoneEnd) / 2
                }
            } else {
                val sidePad = (h * 0.24f).roundToInt().coerceAtLeast(8)
                val baseNeededW = textW + sidePad * 2f
                val deltaPx = (baseNeededW * pctBoost).roundToInt()
                val minSafeW = (textW + 10f).roundToInt()
                newWidth = (baseNeededW + deltaPx).roundToInt().coerceAtLeast(minSafeW)
                newTextOffsetX = newWidth / 2
            }
        } else {
            val baseExtra = (textW * 0.35f)
            val extraPx = (baseExtra * (1f + pctBoost)).roundToInt().coerceAtLeast(0)
            newWidth = orig.width + extraPx
            if (orig.isRtl) {
                newTextOffsetX = orig.textOffsetX + extraPx
            } else if (orig.shouldShowIcon && orig.iconOffsetX > orig.textOffsetX) {
                newIconOffsetX = orig.iconOffsetX + extraPx
            }
        }

        XposedHelpers.setIntField(layoutState, "totalWidthPx", newWidth)
        XposedHelpers.setFloatField(layoutState, "textFontSizePx", newFontSize)
        XposedHelpers.setIntField(layoutState, "iconOffsetX", newIconOffsetX)
        XposedHelpers.setIntField(layoutState, "textOffsetX", newTextOffsetX)
        XposedHelpers.setFloatField(layoutState, "textBaselineY", centeredBaselineY)
    }

    private fun hookComposeBatteryLayout(cl: ClassLoader) {
        runCatching {
            val layoutCls = XposedHelpers.findClass(
                "com.android.systemui.battery.BatteryLayoutState",
                cl
            )
            // Use PRIORITY_HIGHEST so our afterHookedMethod runs AFTER other modules (e.g. Flexy at default priority)
            XposedBridge.hookAllConstructors(layoutCls, object : XC_MethodHook(PRIORITY_HIGHEST) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val ctor = param.method as? java.lang.reflect.Constructor<*>
                    if (ctor?.parameterTypes?.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker") {
                        return
                    }
                    val layoutState = param.thisObject ?: return
                    if (originalMetrics.get(layoutState) != null) return

                    val origWidth = getIntFieldOr(layoutState, "totalWidthPx", 0)
                    val origHeight = getIntFieldOr(layoutState, "totalHeightPx", 0)
                    if (origWidth <= 0 || origHeight <= 0) return

                    val origFontSize = getFloatFieldOr(layoutState, "textFontSizePx", 0f)
                        .let { if (it > 0f) it else origHeight * 0.55f }

                    val orig = OriginalLayoutMetrics(
                        displayLevel = getIntFieldOr(layoutState, "displayLevel", 50),
                        shouldShowIcon = getBooleanFieldOr(layoutState, "shouldShowIcon", false),
                        shouldShowText = getBooleanFieldOr(layoutState, "shouldShowText", false),
                        shouldShowWarning = getBooleanFieldOr(layoutState, "shouldShowWarningText", false),
                        shouldShowBg = getBooleanFieldOr(layoutState, "shouldShowBackground", true),
                        isRtl = getBooleanFieldOr(layoutState, "isRtl", false),
                        width = origWidth,
                        height = origHeight,
                        iconWidth = getIntFieldOr(layoutState, "iconWidthPx", 0),
                        fontSize = origFontSize,
                        iconOffsetX = getIntFieldOr(layoutState, "iconOffsetX", 0),
                        textOffsetX = getIntFieldOr(layoutState, "textOffsetX", 0),
                        textBaselineY = getFloatFieldOr(layoutState, "textBaselineY", origHeight * 0.72f)
                    )
                    originalMetrics.put(layoutState, orig)

                    val cfg = XposedConfig.get()
                    when {
                        FlexyPixelBatteryBridge.isDirectHookActive() -> {
                            // Flexy's onBatteryLayoutStateInit already read our hooked PixelBattery.widthDp/textUnits
                            return
                        }
                        FlexyPixelBatteryBridge.isPriorityFallbackActive() -> {
                            if (cfg.enabled && cfg.statusBarEnabled) {
                                val newW = FlexyPixelBatteryBridge.computeComposeWidthPx(layoutState, appContext, cfg)
                                if (newW > 0) {
                                    XposedHelpers.setIntField(layoutState, "totalWidthPx", newW)
                                }
                            }
                        }
                        else -> applyGeometryToLayoutState(layoutState, orig, cfg)
                    }
                }
            })
            XposedBridge.log("$TAG: Hooked BatteryLayoutState constructors")
        }.onFailure {
            XposedBridge.log("$TAG: BatteryLayoutState hook failed: ${it.message}")
        }
    }

    private fun hookComposeMeasurePolicy(cl: ClassLoader) {
        runCatching {
            val policyCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.SamsungBatteryMeasurePolicy",
                cl
            ) ?: return
            val measureMethods = policyCls.declaredMethods.filter { it.name.startsWith("measure") }
            for (m in measureMethods) {
                // PRIORITY_LOWEST runs AFTER Flexy's MeasureWidthCb.measure at default priority
                XposedBridge.hookMethod(m, object : XC_MethodHook(PRIORITY_LOWEST) {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        readComposeLayoutTick()
                        val layoutState = runCatching {
                            XposedHelpers.getObjectField(param.thisObject, "state")
                        }.getOrNull() ?: return

                        if (FlexyPixelBatteryBridge.isFlexyActive()) {
                            if (cfg.enabled && cfg.statusBarEnabled) {
                                val newW = FlexyPixelBatteryBridge.computeComposeWidthPx(layoutState, appContext, cfg)
                                if (newW > 0) {
                                    XposedHelpers.setIntField(layoutState, "totalWidthPx", newW)
                                }
                            }
                            return
                        }

                        val orig = originalMetrics.get(layoutState) ?: return
                        applyGeometryToLayoutState(layoutState, orig, cfg)
                    }
                })
            }
            if (measureMethods.isNotEmpty()) {
                XposedBridge.log("$TAG: Hooked SamsungBatteryMeasurePolicy (${measureMethods.size})")
            }
        }
    }

    private fun hookComposeBatteryViewAndCanvas(cl: ClassLoader) {
        // 0. Hook parent SamsungBattery composable so live config changes immediately recompute BatteryLayoutState
        runCatching {
            val batteryKtCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.SamsungBatteryKt",
                cl
            )
            if (batteryKtCls != null) {
                XposedBridge.hookAllMethods(batteryKtCls, "SamsungBattery", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        readComposeLayoutTick()
                    }
                })
                XposedBridge.log("$TAG: Hooked SamsungBatteryKt.SamsungBattery")
            }
        }

        // 1. Hook SamsungBatteryComposeView to subscribe Compose composition to our live tick state
        runCatching {
            val viewKtCls = XposedHelpers.findClass(
                "com.android.systemui.battery.view.SamsungBatteryComposeViewKt",
                cl
            )
            XposedBridge.hookAllMethods(viewKtCls, "SamsungBatteryComposeView", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (cfg.enabled && cfg.statusBarEnabled) {
                        readComposeTick()
                    }
                }
            })
            XposedBridge.log("$TAG: Hooked SamsungBatteryComposeViewKt.SamsungBatteryComposeView")
        }.onFailure {
            XposedBridge.log("$TAG: SamsungBatteryComposeView hook failed: ${it.message}")
        }

        // 2. Dynamically locate the Canvas draw lambda (fields: BatteryLayoutState, String, Paint)
        runCatching {
            val layoutCls = XposedHelpers.findClass(
                "com.android.systemui.battery.BatteryLayoutState",
                cl
            )
            var hookedAny = false
            for (idx in 0..15) {
                val lambdaName = "com.android.systemui.battery.view.SamsungBatteryComposeViewKt\$\$ExternalSyntheticLambda$idx"
                val lambdaCls = XposedHelpers.findClassIfExists(lambdaName, cl) ?: continue
                var layoutField: Field? = null
                var stringField: Field? = null
                var paintField: Field? = null
                for (f in lambdaCls.declaredFields) {
                    when (f.type) {
                        layoutCls -> layoutField = f.apply { isAccessible = true }
                        String::class.java -> stringField = f.apply { isAccessible = true }
                        Paint::class.java -> paintField = f.apply { isAccessible = true }
                    }
                }
                if (layoutField != null && stringField != null && paintField != null) {
                    val lf = layoutField
                    val sf = stringField
                    val pf = paintField
                    XposedBridge.hookAllMethods(lambdaCls, "invoke", object : XC_MethodHook(PRIORITY_HIGHEST) {
                        private val origPaintSize = ThreadLocal<Float?>()

                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val cfg = XposedConfig.get()
                            // Subscribe Compose DrawScope directly to our live decimal & layout tickers
                            if (cfg.enabled && cfg.statusBarEnabled) {
                                readComposeTick()
                            }
                            readComposeLayoutTick()

                            if (!cfg.enabled || !cfg.statusBarEnabled) return
                            if (FlexyPixelBatteryBridge.isDirectHookActive()) return

                            val self = param.thisObject ?: return
                            val layoutState = lf.get(self) ?: return

                            if (FlexyPixelBatteryBridge.isPriorityFallbackActive()) {
                                val handled = FlexyPixelBatteryBridge.drawComposeFallback(
                                    drawScope = param.args.firstOrNull(),
                                    layoutState = layoutState,
                                    context = appContext,
                                    cfg = cfg
                                )
                                if (handled) {
                                    param.result = Unit
                                    return
                                }
                            }

                            composeEnteredStock.set(false)
                            originalMetrics.get(layoutState)?.let { orig ->
                                applyGeometryToLayoutState(layoutState, orig, cfg)
                            }
                            val shouldShowText = getBooleanFieldOr(layoutState, "shouldShowText", false)
                            val shouldShowWarning = getBooleanFieldOr(layoutState, "shouldShowWarningText", false)
                            if (!shouldShowText || shouldShowWarning) return

                            val origText = sf.get(self) as? String ?: return
                            val snap = FuelGaugeReader.readSnapshot(
                                context = appContext,
                                forceRefresh = false,
                                fallbackCapMax = cfg.fallbackCapacityMax
                            )
                            val decimalNum = FuelGaugeReader.formatNumber(
                                percent = snap.percent,
                                decimalPlaces = cfg.decimalPlaces,
                                keepHundredClean = cfg.keepHundredClean,
                                useCommaDecimal = cfg.useCommaDecimal
                            )
                            val newText = if (origText.endsWith("%")) "$decimalNum%" else decimalNum
                            sf.set(self, newText)

                            // Sync Paint textSize to current BatteryLayoutState.textFontSizePx (Paint is remembered across recompositions)
                            val paint = pf.get(self) as? Paint ?: return
                            val curSize = paint.textSize
                            origPaintSize.set(curSize)
                            val targetFontSize = getFloatFieldOr(layoutState, "textFontSizePx", 0f)
                            if (targetFontSize > 0f) {
                                paint.textSize = targetFontSize
                            }

                            val totalWidth = getIntFieldOr(layoutState, "totalWidthPx", 0)
                            val totalHeight = getIntFieldOr(layoutState, "totalHeightPx", 0)
                            val shouldShowIcon = getBooleanFieldOr(layoutState, "shouldShowIcon", false)
                            val iconWidth = if (shouldShowIcon) getIntFieldOr(layoutState, "iconWidthPx", 0) else 0
                            val iconOffsetX = if (shouldShowIcon) getIntFieldOr(layoutState, "iconOffsetX", 0) else 0
                            val shouldShowBg = getBooleanFieldOr(layoutState, "shouldShowBackground", true)
                            val isRtl = getBooleanFieldOr(layoutState, "isRtl", false)

                            val availableW = if (shouldShowBg) {
                                if (shouldShowIcon) {
                                    if (!isRtl) {
                                        (totalWidth - iconOffsetX - iconWidth - 10f).coerceAtLeast(16f)
                                    } else {
                                        (iconOffsetX - 10f).coerceAtLeast(16f)
                                    }
                                } else {
                                    (totalWidth - 12f).coerceAtLeast(16f)
                                }
                            } else {
                                (totalWidth - iconWidth - 4f).coerceAtLeast(16f)
                            }
                            val measured = paint.measureText(newText)
                            if (measured > availableW && measured > 0f) {
                                paint.textSize = paint.textSize * (availableW / measured) * 0.98f
                            }

                            // Keep optical vertical center pixel-accurate for the actual Paint & Typeface
                            if (totalHeight > 0) {
                                val b = Rect()
                                paint.getTextBounds(newText, 0, newText.length, b)
                                XposedHelpers.setFloatField(
                                    layoutState,
                                    "textBaselineY",
                                    (totalHeight / 2f) - b.exactCenterY()
                                )
                            }
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val saved = origPaintSize.get()
                            if (saved != null) {
                                origPaintSize.remove()
                                runCatching {
                                    val paint = pf.get(param.thisObject) as? Paint
                                    paint?.textSize = saved
                                }
                            }
                            if (!FlexyPixelBatteryBridge.isFlexyActive() &&
                                composeEnteredStock.get() == false &&
                                FlexyPixelBatteryBridge.confirmFlexyInstalledOrTagged(appContext, null)
                            ) {
                                FlexyPixelBatteryBridge.markPriorityFallbackActive { onConfigChanged() }
                            }
                            composeEnteredStock.remove()
                        }
                    })

                    // Probe hook at PRIORITY_LOWEST to detect when another module (Flexy) short-circuits invoke()
                    XposedBridge.hookAllMethods(lambdaCls, "invoke", object : XC_MethodHook(PRIORITY_LOWEST) {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            composeEnteredStock.set(true)
                        }
                    })

                    hookedAny = true
                    XposedBridge.log("$TAG: Hooked Compose Canvas draw lambda: $lambdaName")
                }
            }
            if (!hookedAny) {
                XposedBridge.log("$TAG: WARNING - Compose draw lambda not matched")
            }
        }.onFailure {
            XposedBridge.log("$TAG: Compose draw lambda hook failed: ${it.message}")
        }
    }

    // -------------------------------------------------------------------------
    // 2. Legacy / AOD SamsungBatteryMeterDrawable + BatteryMeterView (One UI 7 / 8 / 8.5)
    // -------------------------------------------------------------------------

    @Volatile
    private var legacyIconWidthDimenId: Int = -1

    private fun parseBatteryLevelString(text: String): Pair<Boolean, Boolean> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false to false
        val hasPct = trimmed.endsWith("%")
        val body = if (hasPct) trimmed.dropLast(1).trimEnd() else trimmed
        if (body.isEmpty() || !body.all { Character.isDigit(it) }) return false to false
        return true to hasPct
    }

    private fun getLegacyChargingIconWidthPx(drawable: Any, heightPx: Int): Int {
        val ctx = runCatching {
            XposedHelpers.getObjectField(drawable, "context") as? Context
        }.getOrNull() ?: appContext
        if (ctx != null) {
            var id = legacyIconWidthDimenId
            if (id == -1) {
                id = runCatching {
                    ctx.resources.getIdentifier(
                        "drawable_icon_width_battery_percent_on",
                        "dimen",
                        "com.android.systemui"
                    )
                }.getOrDefault(0)
                legacyIconWidthDimenId = id
            }
            if (id != 0) {
                val px = runCatching { ctx.resources.getDimensionPixelSize(id) }.getOrDefault(0)
                if (px > 0) return px
            }
        }
        return (heightPx * 0.34f).roundToInt().coerceAtLeast(6)
    }

    private fun isLegacyShouldDrawIcon(drawable: Any): Boolean {
        return runCatching {
            XposedHelpers.callMethod(drawable, "shouldDrawIcon") as? Boolean ?: false
        }.getOrDefault(false)
    }

    private fun isLegacyRtl(drawable: Any): Boolean {
        return runCatching {
            XposedHelpers.callMethod(drawable, "isRtl") as? Boolean ?: false
        }.getOrDefault(false)
    }

    private fun templateForLevel(intLevel: Int, cfg: com.mahanytt.decimalbattery.core.DecimalBatterySettings): String {
        val dot = if (cfg.useCommaDecimal) "," else "."
        return when {
            intLevel >= 100 && cfg.keepHundredClean -> "100"
            intLevel >= 100 -> if (cfg.decimalPlaces >= 2) "100${dot}00" else "100${dot}0"
            intLevel < 10 -> if (cfg.decimalPlaces >= 2) "8${dot}88" else "8${dot}8"
            else -> if (cfg.decimalPlaces >= 2) "88${dot}88" else "88${dot}8"
        }
    }

    private fun computeLegacyStockWidth(
        drawable: Any,
        origW: Int,
        origH: Int,
        cfg: com.mahanytt.decimalbattery.core.DecimalBatterySettings
    ): Int {
        val showPercent = getBooleanFieldOr(drawable, "showPercentSetting", true)
        val showWarning = getBooleanFieldOr(drawable, "showWarningText", false)
        if (!showPercent || showWarning) return origW

        val hideBg = getBooleanFieldOr(drawable, "notShowBatteryBackgroundSetting", false)
        val ctx = runCatching { XposedHelpers.getObjectField(drawable, "context") as? Context }.getOrNull() ?: appContext
        val snap = FuelGaugeReader.readSnapshot(
            context = ctx,
            forceRefresh = false,
            fallbackCapMax = cfg.fallbackCapacityMax
        )
        val baseTemplate = templateForLevel(snap.intCapacity, cfg)
        val template = if (hideBg) "$baseTemplate%" else baseTemplate

        val textPaint = runCatching { XposedHelpers.getObjectField(drawable, "textPaint") as? Paint }.getOrNull()
        val baseFont = originalLegacyBaseFont.get(drawable)
            ?: getFloatFieldOr(drawable, "fontSize", origH * 0.78f)
        val scaledFont = baseFont * (cfg.pillTextScalePct / 100f)

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = textPaint?.typeface ?: measureTypeface
            textSize = scaledFont
        }
        val textW = measurePaint.measureText(template)
        val drawIcon = isLegacyShouldDrawIcon(drawable)
        val pctBoost = cfg.pillWidthBoostPct / 100f

        return if (!hideBg) {
            if (drawIcon) {
                val iconW = getLegacyChargingIconWidthPx(drawable, origH)
                val boltGap = getIntFieldOr(drawable, "icongap", (origH * 0.13f).roundToInt()).coerceAtLeast(3)
                val leftPad = (origH * 0.18f).roundToInt().coerceAtLeast(4)
                val rightPad = (origH * 0.20f).roundToInt().coerceAtLeast(leftPad)
                val baseNeededW = leftPad + iconW + boltGap + textW + rightPad
                val deltaPx = (baseNeededW * pctBoost).roundToInt()

                val effLeft = (leftPad + deltaPx * 0.42f).roundToInt().coerceAtLeast(3)
                val effGap = (boltGap + deltaPx * 0.16f).roundToInt().coerceAtLeast(2)
                val effRight = (rightPad + deltaPx * 0.42f).roundToInt().coerceAtLeast(4)
                val minSafeW = (effLeft + iconW + effGap + textW + effRight).roundToInt()
                (baseNeededW + deltaPx).roundToInt().coerceAtLeast(minSafeW)
            } else {
                val sidePad = (origH * 0.24f).roundToInt().coerceAtLeast(6)
                val baseNeededW = textW + sidePad * 2f
                val deltaPx = (baseNeededW * pctBoost).roundToInt()
                val minSafeW = (textW + 8f).roundToInt()
                (baseNeededW + deltaPx).roundToInt().coerceAtLeast(minSafeW)
            }
        } else {
            val iconW = if (drawIcon) {
                getLegacyChargingIconWidthPx(drawable, origH) +
                    getIntFieldOr(drawable, "icongap", (origH * 0.12f).roundToInt()).coerceAtLeast(3)
            } else {
                0
            }
            val baseNeededW = textW + iconW + (origH * 0.16f)
            val minSafeW = (textW + iconW + 4f).roundToInt()
            (baseNeededW * (1f + pctBoost)).roundToInt().coerceAtLeast(minSafeW)
        }
    }

    private fun computeLegacyBlockOriginX(
        drawable: Any,
        intrinsicW: Int,
        intrinsicH: Int,
        textW: Float,
        forIconLeft: Boolean
    ): Float? {
        val showPercent = getBooleanFieldOr(drawable, "showPercentSetting", true)
        val showWarning = getBooleanFieldOr(drawable, "showWarningText", false)
        if (!showPercent || showWarning) return null

        val drawIcon = isLegacyShouldDrawIcon(drawable)
        if (!drawIcon) {
            return if (forIconLeft) null else intrinsicW / 2f
        }

        val iconW = getLegacyChargingIconWidthPx(drawable, intrinsicH)
        val gap = getIntFieldOr(drawable, "icongap", (intrinsicH * 0.13f).roundToInt()).coerceAtLeast(3)
        val blockW = iconW + gap + textW
        val startX = ((intrinsicW - blockW) / 2f).coerceAtLeast(3f)
        val rtl = isLegacyRtl(drawable)

        return if (forIconLeft) {
            if (!rtl) startX else startX + textW + gap
        } else {
            if (!rtl) startX + iconW + gap + textW / 2f else startX + textW / 2f
        }
    }

    private fun ensureLegacyCanvasHookInstalled() {
        if (!legacyCanvasHooked.compareAndSet(false, true)) return
        runCatching {
            // Intercept Canvas.drawText ONLY once a legacy SamsungBatteryMeterDrawable exists
            XposedHelpers.findAndHookMethod(
                Canvas::class.java,
                "drawText",
                String::class.java,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Paint::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = activeLegacyDrawable.get() ?: return
                        val text = param.args[0] as? String ?: return
                        val (isLevel, hasPct) = parseBatteryLevelString(text)
                        if (!isLevel) return

                        val cfg = XposedConfig.get()
                        val alreadyPrepared = activeLegacyDecimalText.get()
                        val dec = if (alreadyPrepared != null && alreadyPrepared.endsWith("%") == hasPct) {
                            alreadyPrepared
                        } else {
                            val snap = FuelGaugeReader.readSnapshot(
                                context = appContext,
                                forceRefresh = false,
                                fallbackCapMax = cfg.fallbackCapacityMax
                            )
                            val formatted = FuelGaugeReader.formatNumber(
                                percent = snap.percent,
                                decimalPlaces = cfg.decimalPlaces,
                                keepHundredClean = cfg.keepHundredClean,
                                useCommaDecimal = cfg.useCommaDecimal
                            )
                            if (hasPct) "$formatted%" else formatted
                        }
                        param.args[0] = dec

                        // Only resize Paint directly here if getTextBounds hook didn't prepare it
                        if (savedPaintSize.get() == null) {
                            val paint = param.args[3] as? Paint ?: return
                            val intrinsicW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                            val origSize = paint.textSize
                            val targetScale = (cfg.pillTextScalePct / 100f) *
                                (if (cfg.decimalPlaces >= 2) 0.92f else 1.0f)
                            savedCanvasPaintSize.set(origSize)
                            paint.textSize = origSize * targetScale

                            val maxW = (intrinsicW * 0.84f).coerceAtLeast(16f)
                            val measured = paint.measureText(dec)
                            if (measured > maxW && measured > 0f) {
                                paint.textSize = paint.textSize * (maxW / measured) * 0.96f
                            }
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        val saved = savedCanvasPaintSize.get()
                        if (saved != null) {
                            savedCanvasPaintSize.remove()
                            (param.args[3] as? Paint)?.textSize = saved
                        }
                    }
                }
            )
            XposedBridge.log("$TAG: Lazily installed legacy Canvas.drawText hook")
        }.onFailure {
            legacyCanvasHooked.set(false)
            XposedBridge.log("$TAG: Lazy Canvas.drawText hook failed: ${it.message}")
        }
    }

    private fun hookLegacyBatteryDrawable(cl: ClassLoader) {
        runCatching {
            val drawableCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.SamsungBatteryMeterDrawable",
                cl
            ) ?: return

            // Track live instances, lazily arm Canvas.drawText hook, and capture original fontSize
            XposedBridge.hookAllConstructors(drawableCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    ensureLegacyCanvasHookInstalled()
                    val instance = param.thisObject ?: return
                    synchronized(legacyDrawables) {
                        legacyDrawables.add(instance)
                    }
                    if (appContext == null) {
                        val ctx = (param.args.firstOrNull() as? Context)?.applicationContext
                        if (ctx != null) {
                            appContext = ctx
                            FlexyPixelBatteryBridge.updateAppContext(ctx)
                            DecimalBatteryEntry.ensureReceiverRegistered(ctx) { onConfigChanged() }
                        }
                    }
                    val baseFont = getFloatFieldOr(instance, "fontSize", 0f)
                    if (baseFont > 0f && originalLegacyBaseFont.get(instance) == null) {
                        originalLegacyBaseFont.put(instance, baseFont)
                    }
                }
            })

            // Widen drawable bounds dynamically on resizeDrawable()
            XposedBridge.hookAllMethods(drawableCls, "resizeDrawable", object : XC_MethodHook(PRIORITY_HIGHEST) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.statusBarEnabled) return
                    if (FlexyPixelBatteryBridge.isFlexyActive()) return
                    val drawable = param.thisObject as? Drawable ?: return
                    val origW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                    val origH = getIntFieldOr(drawable, "intrinsicHeight", 0)
                    if (origW <= 0 || origH <= 0) return

                    val newW = computeLegacyStockWidth(drawable, origW, origH, cfg)
                    XposedHelpers.setIntField(drawable, "intrinsicWidth", newW)
                    drawable.setBounds(0, 0, newW, origH)
                }
            })

            // Sync getIntrinsicWidth() when Flexy runs in priority-boundary fallback mode
            runCatching {
                XposedHelpers.findAndHookMethod(
                    drawableCls,
                    "getIntrinsicWidth",
                    object : XC_MethodHook(PRIORITY_HIGHEST) {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val cfg = XposedConfig.get()
                            if (!cfg.enabled || !cfg.statusBarEnabled) return
                            if (!FlexyPixelBatteryBridge.isPriorityFallbackActive()) return
                            val targetW = FlexyPixelBatteryBridge.computeLegacyWidthPx(
                                drawable = param.thisObject ?: return,
                                context = appContext,
                                cfg = cfg
                            )
                            if (targetW > 0) {
                                param.result = targetW
                            }
                        }
                    }
                )
            }

            // Intercept draw(Canvas) at PRIORITY_HIGHEST (handles Flexy fallback + scopes stock text hooks)
            XposedBridge.hookAllMethods(drawableCls, "draw", object : XC_MethodHook(PRIORITY_HIGHEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    val self = param.thisObject ?: return
                    val canvas = param.args.firstOrNull() as? Canvas ?: return

                    if (cfg.enabled && cfg.statusBarEnabled) {
                        if (FlexyPixelBatteryBridge.isDirectHookActive()) {
                            return
                        }
                        if (FlexyPixelBatteryBridge.isPriorityFallbackActive()) {
                            if (FlexyPixelBatteryBridge.drawLegacyFallback(self, canvas, appContext, cfg)) {
                                param.result = null
                                return
                            }
                        }
                        ensureLegacyCanvasHookInstalled()
                        legacyEnteredStock.set(false)
                        activeLegacyDrawable.set(self)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val self = param.thisObject
                    val savedSize = savedPaintSize.get()
                    if (savedSize != null) {
                        savedPaintSize.remove()
                        if (self != null) {
                            runCatching {
                                (XposedHelpers.getObjectField(self, "textPaint") as? Paint)?.textSize = savedSize
                            }
                        }
                    }
                    activeLegacyDecimalText.remove()
                    activeLegacyDrawable.remove()

                    if (!FlexyPixelBatteryBridge.isFlexyActive() &&
                        legacyEnteredStock.get() == false &&
                        FlexyPixelBatteryBridge.confirmFlexyInstalledOrTagged(appContext, self)
                    ) {
                        FlexyPixelBatteryBridge.markPriorityFallbackActive { onConfigChanged() }
                    }
                    legacyEnteredStock.remove()
                }
            })

            // Probe hook at PRIORITY_LOWEST to detect if Flexy short-circuited draw(Canvas)
            XposedBridge.hookAllMethods(drawableCls, "draw", object : XC_MethodHook(PRIORITY_LOWEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    legacyEnteredStock.set(true)
                }
            })

            // Replace numeric text in getTextBounds(String) so vertical & horizontal measurements match decimals
            runCatching {
                XposedHelpers.findAndHookMethod(
                    drawableCls,
                    "getTextBounds",
                    String::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val drawable = activeLegacyDrawable.get() ?: return
                            if (param.thisObject !== drawable) return
                            val raw = param.args.firstOrNull() as? String ?: return
                            val (isLevel, hasPct) = parseBatteryLevelString(raw)
                            if (!isLevel) return

                            val cfg = XposedConfig.get()
                            val ctx = runCatching {
                                XposedHelpers.getObjectField(drawable, "context") as? Context
                            }.getOrNull() ?: appContext
                            val snap = FuelGaugeReader.readSnapshot(
                                context = ctx,
                                forceRefresh = false,
                                fallbackCapMax = cfg.fallbackCapacityMax
                            )
                            val num = FuelGaugeReader.formatNumber(
                                percent = snap.percent,
                                decimalPlaces = cfg.decimalPlaces,
                                keepHundredClean = cfg.keepHundredClean,
                                useCommaDecimal = cfg.useCommaDecimal
                            )
                            val dec = if (hasPct) "$num%" else num
                            param.args[0] = dec
                            activeLegacyDecimalText.set(dec)

                            val textPaint = runCatching {
                                XposedHelpers.getObjectField(drawable, "textPaint") as? Paint
                            }.getOrNull() ?: return

                            if (savedPaintSize.get() == null) {
                                savedPaintSize.set(textPaint.textSize)
                            }
                            val baseFont = originalLegacyBaseFont.get(drawable) ?: textPaint.textSize
                            val targetScale = (cfg.pillTextScalePct / 100f) *
                                (if (cfg.decimalPlaces >= 2) 0.92f else 1.0f)
                            textPaint.textSize = baseFont * targetScale

                            val intrinsicW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                            val intrinsicH = getIntFieldOr(drawable, "intrinsicHeight", 0)
                            if (intrinsicW > 0 && intrinsicH > 0) {
                                val drawIcon = isLegacyShouldDrawIcon(drawable)
                                val iconReserve = if (drawIcon) {
                                    getLegacyChargingIconWidthPx(drawable, intrinsicH) +
                                        getIntFieldOr(drawable, "icongap", (intrinsicH * 0.13f).roundToInt()).coerceAtLeast(3) + 6f
                                } else {
                                    8f
                                }
                                val maxW = (intrinsicW - iconReserve).coerceAtLeast(12f)
                                val measured = textPaint.measureText(dec)
                                if (measured > maxW && measured > 0f) {
                                    textPaint.textSize = textPaint.textSize * (maxW / measured) * 0.96f
                                }
                                runCatching {
                                    XposedHelpers.setFloatField(drawable, "textMeasuredWidth", textPaint.measureText(dec))
                                }
                            }
                        }
                    }
                )
            }

            // Sync textMeasuredWidth & balance textOriginX alongside charging icon
            runCatching {
                XposedHelpers.findAndHookMethod(
                    drawableCls,
                    "getTextOriginX",
                    Rect::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val drawable = activeLegacyDrawable.get() ?: return
                            if (param.thisObject !== drawable) return
                            val dec = activeLegacyDecimalText.get() ?: return
                            val textPaint = runCatching {
                                XposedHelpers.getObjectField(drawable, "textPaint") as? Paint
                            }.getOrNull() ?: return
                            val textW = textPaint.measureText(dec)
                            runCatching {
                                XposedHelpers.setFloatField(drawable, "textMeasuredWidth", textW)
                            }
                            val intrinsicW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                            val intrinsicH = getIntFieldOr(drawable, "intrinsicHeight", 0)
                            if (intrinsicW <= 0 || intrinsicH <= 0) return

                            val centeredX = computeLegacyBlockOriginX(
                                drawable = drawable,
                                intrinsicW = intrinsicW,
                                intrinsicH = intrinsicH,
                                textW = textW,
                                forIconLeft = false
                            )
                            if (centeredX != null) {
                                param.result = centeredX
                            }
                        }
                    }
                )
            }

            // Align charging bolt bounds cleanly with widened decimal text
            runCatching {
                XposedHelpers.findAndHookMethod(
                    drawableCls,
                    "getChargingIconBounds",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val drawable = activeLegacyDrawable.get() ?: return
                            if (param.thisObject !== drawable) return
                            val rect = param.result as? Rect ?: return
                            val dec = activeLegacyDecimalText.get() ?: return
                            val textPaint = runCatching {
                                XposedHelpers.getObjectField(drawable, "textPaint") as? Paint
                            }.getOrNull() ?: return
                            val intrinsicW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                            val intrinsicH = getIntFieldOr(drawable, "intrinsicHeight", 0)
                            if (intrinsicW <= 0 || intrinsicH <= 0) return

                            val iconLeft = computeLegacyBlockOriginX(
                                drawable = drawable,
                                intrinsicW = intrinsicW,
                                intrinsicH = intrinsicH,
                                textW = textPaint.measureText(dec),
                                forIconLeft = true
                            )
                            if (iconLeft != null) {
                                rect.offsetTo(iconLeft.roundToInt(), rect.top)
                            }
                        }
                    }
                )
            }

            // Sync BatteryMeterView's ImageView LayoutParams width on One UI 7 / 8 / 8.5 (grow AND shrink) + Flexy
            val meterViewCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.BatteryMeterView",
                cl
            )
            if (meterViewCls != null) {
                XposedBridge.hookAllConstructors(meterViewCls, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val viewObj = param.thisObject ?: return
                        synchronized(legacyMeterViews) {
                            legacyMeterViews.add(viewObj)
                        }
                        if (appContext == null && viewObj is View) {
                            val ctx = viewObj.context?.applicationContext
                            if (ctx != null) {
                                appContext = ctx
                                FlexyPixelBatteryBridge.updateAppContext(ctx)
                                DecimalBatteryEntry.ensureReceiverRegistered(ctx) { onConfigChanged() }
                            }
                        }
                    }
                })

                val scaleHook = object : XC_MethodHook(PRIORITY_HIGHEST) {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val viewObj = param.thisObject ?: return
                        synchronized(legacyMeterViews) {
                            legacyMeterViews.add(viewObj)
                        }
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.statusBarEnabled) return
                        if (FlexyPixelBatteryBridge.isDirectHookActive()) {
                            // Flexy's BatteryHook.resize already called our hooked PixelBattery.widthDp/textUnits
                            return
                        }
                        val iconView = runCatching {
                            XposedHelpers.getObjectField(viewObj, "mBatteryIconView") as? ImageView
                        }.getOrNull() ?: return
                        val drawable = runCatching {
                            XposedHelpers.getObjectField(viewObj, "mSamsungDrawable")
                        }.getOrNull() ?: return
                        val lp = iconView.layoutParams as? ViewGroup.MarginLayoutParams ?: return

                        val targetW = if (FlexyPixelBatteryBridge.isPriorityFallbackActive() ||
                            iconView.getTag(FlexyPixelBatteryBridge.FLEXY_HEIGHT_TAG) is Int
                        ) {
                            val flexyH = (iconView.getTag(FlexyPixelBatteryBridge.FLEXY_HEIGHT_TAG) as? Int)
                                ?: (lp.height - 2).coerceAtLeast(1)
                            FlexyPixelBatteryBridge.computeLegacyWidthPx(
                                drawable = drawable,
                                context = iconView.context ?: appContext,
                                cfg = cfg,
                                heightOverride = flexyH
                            )
                        } else {
                            val ratio = runCatching { XposedHelpers.getFloatField(viewObj, "mRatio") }.getOrDefault(1f)
                            val intrinsicW = getIntFieldOr(drawable, "intrinsicWidth", 0)
                            if (intrinsicW > 0) (intrinsicW * ratio.coerceAtLeast(0.5f)).roundToInt() else 0
                        }

                        if (targetW > 0 && lp.width != targetW) {
                            lp.width = targetW
                            iconView.layoutParams = lp
                        }
                    }
                }

                for (methodName in arrayOf("scaleBatteryMeterViewsLegacy", "scaleBatteryMeterViews")) {
                    if (meterViewCls.declaredMethods.any { it.name == methodName }) {
                        XposedBridge.hookAllMethods(meterViewCls, methodName, scaleHook)
                    }
                }
            }

            XposedBridge.log("$TAG: Hooked SamsungBatteryMeterDrawable & BatteryMeterView")
        }.onFailure {
            XposedBridge.log("$TAG: Legacy battery drawable hook failed: ${it.message}")
        }
    }

    // -------------------------------------------------------------------------
    // 2B. Classic AOSP / Pixel / LineageOS BatteryMeterView + SettingsLib Utils
    // -------------------------------------------------------------------------

    private fun hookAospClassicBatteryMeterView(cl: ClassLoader) {
        runCatching {
            val meterViewCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.BatteryMeterView",
                cl
            ) ?: return
            if (XposedHelpers.findFieldIfExists(meterViewCls, "mBatteryPercentView") == null) {
                return
            }

            XposedBridge.hookAllConstructors(meterViewCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    synchronized(aospMeterViews) {
                        aospMeterViews.add(param.thisObject)
                    }
                }
            })

            XposedBridge.hookAllMethods(meterViewCls, "updatePercentText", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.statusBarEnabled) return
                    val tv = runCatching {
                        XposedHelpers.getObjectField(param.thisObject, "mBatteryPercentView") as? TextView
                    }.getOrNull() ?: return
                    val cur = tv.text?.toString() ?: return
                    if (cur.isBlank()) return
                    val snap = FuelGaugeReader.readSnapshot(
                        context = tv.context ?: appContext,
                        forceRefresh = false,
                        fallbackCapMax = cfg.fallbackCapacityMax
                    )
                    val dec = FuelGaugeReader.formatNumber(
                        snap.percent,
                        cfg.decimalPlaces,
                        cfg.keepHundredClean,
                        cfg.useCommaDecimal
                    )
                    val updated = FuelGaugeReader.replaceIntegerPercentInText(cur, snap.intCapacity, "$dec%")
                    if (updated.toString() != cur) {
                        tv.text = updated
                    } else if (cur.trim().all { it.isDigit() }) {
                        tv.text = dec
                    }
                }
            })
            XposedBridge.log("$TAG: Hooked AOSP classic BatteryMeterView.updatePercentText")
        }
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
                        if (!cfg.enabled || !cfg.statusBarEnabled) return
                        val level = param.args[0] as? Int ?: return
                        if (level !in 0..100) return
                        val snap = FuelGaugeReader.readSnapshot(
                            context = appContext,
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        if (level != snap.intCapacity) return
                        val isBatteryCaller = Throwable().stackTrace.take(8).any { frame ->
                            val cn = frame.className.lowercase()
                            cn.contains("battery") || cn.contains("charging")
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
            XposedBridge.log("$TAG: Hooked SystemUI SettingsLib Utils.formatPercentage")
        }
    }

    // -------------------------------------------------------------------------
    // 3. Status Bar Charging Popup Chip (SamsungBatteryStatusChip)
    // -------------------------------------------------------------------------

    private fun hookStatusBarChargingChip(cl: ClassLoader) {
        runCatching {
            val chipCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.events.SamsungBatteryStatusChip",
                cl
            ) ?: return
            XposedBridge.hookAllMethods(chipCls, "setBatteryLevel", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    val tv = XposedHelpers.getObjectField(param.thisObject, "batteryLevelText") as? TextView ?: return
                    val snap = FuelGaugeReader.readSnapshot(
                        context = tv.context ?: appContext,
                        forceRefresh = true,
                        fallbackCapMax = cfg.fallbackCapacityMax
                    )
                    val cur = tv.text?.toString() ?: ""
                    val dec = FuelGaugeReader.formatNumber(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
                    tv.text = if (cur.contains("%")) "$dec%" else dec
                }
            })
            XposedBridge.log("$TAG: Hooked SamsungBatteryStatusChip")
        }
    }

    // -------------------------------------------------------------------------
    // 4. Lock Screen Now Bar Charging Pill (ChargerNowBarView)
    // -------------------------------------------------------------------------

    private fun hookChargerNowBarView(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.power.view.ChargerNowBarView",
                cl
            ) ?: return
            for (m in cls.declaredMethods) {
                if (m.name.contains("BatteryLevel", ignoreCase = true) ||
                    m.name.contains("Charging", ignoreCase = true) ||
                    m.name.contains("Update", ignoreCase = true)
                ) {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val cfg = XposedConfig.get()
                            if (!cfg.enabled || !cfg.lockScreenEnabled) return
                            runCatching {
                                val lazyTv = XposedHelpers.getObjectField(param.thisObject, "batteryLevel\$delegate")
                                val tv = XposedHelpers.callMethod(lazyTv, "getValue") as? TextView ?: return
                                val cur = tv.text?.toString() ?: return
                                if (cur.isBlank() || cur.contains(".") || cur.contains(",")) return
                                val snap = FuelGaugeReader.readSnapshot(
                                    context = tv.context ?: appContext,
                                    forceRefresh = false,
                                    fallbackCapMax = cfg.fallbackCapacityMax
                                )
                                val dec = FuelGaugeReader.formatNumber(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
                                tv.text = if (cur.contains("%")) "$dec%" else dec
                            }
                        }
                    })
                }
            }
            XposedBridge.log("$TAG: Hooked ChargerNowBarView")
        }
    }

    // -------------------------------------------------------------------------
    // 5. Lock Screen Charging Indication Text (KeyguardIndicationController)
    // -------------------------------------------------------------------------

    private fun hookKeyguardIndication(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.KeyguardIndicationController",
                cl
            ) ?: return
            XposedBridge.hookAllMethods(
                cls,
                "computePowerChargingStringIndication",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.lockScreenEnabled) return
                        val result = param.result as? CharSequence ?: return
                        val snap = FuelGaugeReader.readSnapshot(
                            context = appContext,
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        val intLevel = runCatching {
                            XposedHelpers.getIntField(param.thisObject, "mBatteryLevel")
                        }.getOrDefault(snap.intCapacity)
                        val decPct = FuelGaugeReader.formatPercent(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
                        param.result = FuelGaugeReader.replaceIntegerPercentInText(result, intLevel, decPct).toString()
                    }
                }
            )
            XposedBridge.log("$TAG: Hooked KeyguardIndicationController")
        }
    }

    // -------------------------------------------------------------------------
    // 6. Charging Notification (ChargingNotificationTextFormatter)
    // -------------------------------------------------------------------------

    private fun hookChargingNotification(cl: ClassLoader) {
        runCatching {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.systemui.power.feature.charginginfo.ChargingNotificationTextFormatter",
                cl
            ) ?: return
            XposedBridge.hookAllMethods(cls, "getContentText", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.lockScreenEnabled) return
                    val result = param.result as? CharSequence ?: return
                    val snap = FuelGaugeReader.readSnapshot(
                        context = appContext,
                        forceRefresh = false,
                        fallbackCapMax = cfg.fallbackCapacityMax
                    )
                    val decPct = FuelGaugeReader.formatPercent(snap.percent, cfg.decimalPlaces, cfg.keepHundredClean, cfg.useCommaDecimal)
                    param.result = FuelGaugeReader.replaceIntegerPercentInText(result, snap.intCapacity, decPct).toString()
                }
            })
            XposedBridge.log("$TAG: Hooked ChargingNotificationTextFormatter")
        }
    }

    // -------------------------------------------------------------------------
    // 7. Dynamically loaded AOD plugin views inside SystemUI process
    // -------------------------------------------------------------------------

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
