package com.mahanytt.decimalbattery.xposed

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.view.View
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.XposedConfig
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Compatibility bridge for Flexy's Pixel / iOS 27 Status Icons (`dev.flexy.pixelstatusicons`).
 *
 * Works with both deployment models:
 * 1. **Direct / ROM-integrated / LSPosed ClassLoader hook**: Hooks `PixelBattery.draw`,
 *    `PixelBattery.widthDp`, and `PixelBattery.textUnits` directly inside whichever ClassLoader
 *    hosts `dev.flexy.pixelstatusicons` (SystemUI dex in UN1CA/ProjectZesT or Flexy's LSPosed
 *    module ClassLoader discovered when its observers/listeners attach).
 * 2. **Priority boundary fallback**: If Flexy runs in an isolated LSPosed ClassLoader loaded in an
 *    order where our discovery hook didn't fire first, detects Flexy short-circuiting stock
 *    `SamsungBatteryMeterDrawable.draw` or Compose `drawLambda.invoke` (when tag `0x7f7f0a01` or
 *    package `dev.flexy.pixelstatusicons` is present) and takes over rendering via
 *    [PixelStyleBatteryRenderer] + priority-ordered width sizing.
 */
object FlexyPixelBatteryBridge {
    private const val TAG = "DecimalBattery[Flexy]"
    private const val FLEXY_PKG = "dev.flexy.pixelstatusicons"
    const val FLEXY_HEIGHT_TAG = 0x7f7f0a01

    private val directHookInstalled = AtomicBoolean(false)
    private val priorityFallbackActive = AtomicBoolean(false)
    private val discoveryInstalled = AtomicBoolean(false)
    private val appContextRef = AtomicReference<Context?>(null)

    @Volatile
    private var pixelBatteryClass: Class<*>? = null
    @Volatile
    private var nativeBridgeClass: Class<*>? = null
    @Volatile
    private var batteryModeClass: Class<*>? = null
    @Volatile
    private var boltFixClass: Class<*>? = null
    @Volatile
    private var fontFixClass: Class<*>? = null
    @Volatile
    private var shadeCtxClass: Class<*>? = null

    @Volatile
    private var cachedPkgInstalled: Boolean? = null
    @Volatile
    private var cachedFlexyTypeface: Typeface? = null
    @Volatile
    private var cachedFlexyTypefaceAtMs: Long = 0L

    fun init(systemUiClassLoader: ClassLoader, appContextProvider: () -> Context?, onFlexyActivated: () -> Unit) {
        appContextRef.set(appContextProvider())
        if (tryHookClassLoader(systemUiClassLoader, appContextProvider, onFlexyActivated)) {
            return
        }
        installClassLoaderDiscovery(appContextProvider, onFlexyActivated)
    }

    fun updateAppContext(context: Context?) {
        if (context != null) {
            appContextRef.compareAndSet(null, context)
        }
    }

    fun isDirectHookActive(): Boolean = directHookInstalled.get() && isNativeBridgeEnabled()

    fun isPriorityFallbackActive(): Boolean = !directHookInstalled.get() && priorityFallbackActive.get()

    fun isFlexyActive(): Boolean = isDirectHookActive() || isPriorityFallbackActive()

    fun isNativeBridgeEnabled(): Boolean {
        val bridge = nativeBridgeClass ?: return true
        return runCatching {
            XposedHelpers.callStaticMethod(bridge, "isEnabled") as? Boolean ?: true
        }.getOrDefault(true)
    }

    fun isIconOnlyMode(): Boolean {
        val mode = batteryModeClass ?: return false
        return runCatching {
            XposedHelpers.callStaticMethod(mode, "iconOnly") as? Boolean ?: false
        }.getOrDefault(false)
    }

    private fun resolveFlexyTypeface(): Typeface? {
        val cls = fontFixClass ?: return null
        val now = System.currentTimeMillis()
        if (cachedFlexyTypeface != null && (now - cachedFlexyTypefaceAtMs) < 3000L) {
            return cachedFlexyTypeface
        }
        val tf = runCatching {
            val paint = XposedHelpers.callStaticMethod(cls, "makeDigitPaint") as? Paint
            paint?.typeface
        }.getOrNull()
        cachedFlexyTypeface = tf
        cachedFlexyTypefaceAtMs = now
        return tf
    }

    private fun resetFlexyStaticDrawState() {
        pixelBatteryClass?.let { pbCls ->
            runCatching { XposedHelpers.setStaticBooleanField(pbCls, "hideBackground", false) }
        }
        boltFixClass?.let { bfCls ->
            runCatching { XposedHelpers.callStaticMethod(bfCls, "clearDraw") }
        }
    }

    /**
     * Installs minimal one-shot hooks to spot `dev.flexy.pixelstatusicons` when it runs inside
     * its own LSPosed module ClassLoader inside SystemUI.
     */
    private fun installClassLoaderDiscovery(
        appContextProvider: () -> Context?,
        onFlexyActivated: () -> Unit
    ) {
        if (!discoveryInstalled.compareAndSet(false, true)) return

        runCatching {
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "addOnLayoutChangeListener",
                View.OnLayoutChangeListener::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (directHookInstalled.get()) return
                        val listener = param.args.firstOrNull() ?: return
                        if (listener.javaClass.name.startsWith("$FLEXY_PKG.")) {
                            tryHookClassLoader(listener.javaClass.classLoader, appContextProvider, onFlexyActivated)
                        }
                    }
                }
            )
        }

        runCatching {
            XposedBridge.hookAllMethods(
                ContentResolver::class.java,
                "registerContentObserver",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (directHookInstalled.get()) return
                        val observer = param.args.firstOrNull { it is ContentObserver } ?: return
                        if (observer.javaClass.name.startsWith("$FLEXY_PKG.")) {
                            tryHookClassLoader(observer.javaClass.classLoader, appContextProvider, onFlexyActivated)
                        }
                    }
                }
            )
        }
    }

    @Synchronized
    fun tryHookClassLoader(
        cl: ClassLoader?,
        appContextProvider: () -> Context?,
        onFlexyActivated: () -> Unit
    ): Boolean {
        if (cl == null || directHookInstalled.get()) return directHookInstalled.get()
        val pbCls = XposedHelpers.findClassIfExists("$FLEXY_PKG.PixelBattery", cl) ?: return false
        if (!directHookInstalled.compareAndSet(false, true)) return true

        pixelBatteryClass = pbCls
        nativeBridgeClass = XposedHelpers.findClassIfExists("$FLEXY_PKG.NativeIconsBridge", cl)
        batteryModeClass = XposedHelpers.findClassIfExists("$FLEXY_PKG.BatteryMode", cl)
        boltFixClass = XposedHelpers.findClassIfExists("$FLEXY_PKG.BoltFix", cl)
        fontFixClass = XposedHelpers.findClassIfExists("$FLEXY_PKG.FontFix", cl)
        shadeCtxClass = XposedHelpers.findClassIfExists("$FLEXY_PKG.ShadeCtx", cl)

        // Hook PixelBattery.widthDp(boolean charging, boolean powerSave) -> float
        runCatching {
            XposedHelpers.findAndHookMethod(
                pbCls,
                "widthDp",
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.statusBarEnabled || !isNativeBridgeEnabled()) return
                        if (isIconOnlyMode()) return
                        val charging = param.args[0] as? Boolean ?: false
                        val ctx = appContextProvider() ?: appContextRef.get()
                        val snap = FuelGaugeReader.readSnapshot(
                            context = ctx,
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        param.result = PixelStyleBatteryRenderer.computeBodyAndCapWidthUnits(
                            snap = snap,
                            cfg = cfg,
                            charging = charging,
                            context = ctx,
                            typefaceOverride = resolveFlexyTypeface()
                        )
                    }
                }
            )
        }.onFailure { XposedBridge.log("$TAG: widthDp hook failed: ${it.message}") }

        // Hook PixelBattery.textUnits(int level, Glyph attribution) -> float
        runCatching {
            XposedBridge.hookAllMethods(pbCls, "textUnits", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.statusBarEnabled || !isNativeBridgeEnabled()) return
                    val hasAttr = param.args.getOrNull(1) != null
                    val ctx = appContextProvider() ?: appContextRef.get()
                    val snap = FuelGaugeReader.readSnapshot(
                        context = ctx,
                        forceRefresh = false,
                        fallbackCapMax = cfg.fallbackCapacityMax
                    )
                    param.result = PixelStyleBatteryRenderer.computeTextOnlyWidthUnits(
                        snap = snap,
                        cfg = cfg,
                        hasAttribution = hasAttr,
                        context = ctx,
                        typefaceOverride = resolveFlexyTypeface()
                    )
                }
            })
        }.onFailure { XposedBridge.log("$TAG: textUnits hook failed: ${it.message}") }

        // Hook PixelBattery.draw(Canvas, Rect, int level, boolean charging, boolean powerSave, int tint, boolean darkTheme, boolean showPercent)
        runCatching {
            XposedHelpers.findAndHookMethod(
                pbCls,
                "draw",
                Canvas::class.java,
                Rect::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = XposedConfig.get()
                        if (!cfg.enabled || !cfg.statusBarEnabled || !isNativeBridgeEnabled()) return

                        val canvas = param.args[0] as? Canvas ?: return
                        val bounds = param.args[1] as? Rect ?: return
                        val charging = param.args[3] as? Boolean ?: false
                        val powerSave = param.args[4] as? Boolean ?: false
                        val tint = param.args[5] as? Int ?: Color.WHITE
                        val darkTheme = param.args[6] as? Boolean ?: false
                        val showPercent = param.args[7] as? Boolean ?: true

                        val hideBackground = runCatching {
                            XposedHelpers.getStaticBooleanField(pbCls, "hideBackground")
                        }.getOrDefault(false)

                        // In Flexy's dual icon-only + separate percentage text mode, let Flexy draw its pure icon-only capsule
                        if (!showPercent && !hideBackground) return

                        // Always reset static draw flags before returning early so state cannot leak across calls
                        resetFlexyStaticDrawState()
                        param.result = null

                        if (bounds.isEmpty) return

                        val ctx = appContextProvider() ?: appContextRef.get()
                        val snap = FuelGaugeReader.readSnapshot(
                            context = ctx,
                            forceRefresh = false,
                            fallbackCapMax = cfg.fallbackCapacityMax
                        )
                        PixelStyleBatteryRenderer.draw(
                            canvas = canvas,
                            bounds = bounds,
                            snap = snap,
                            cfg = cfg,
                            charging = charging,
                            powerSave = powerSave,
                            tint = tint,
                            darkTheme = darkTheme,
                            showPercent = showPercent,
                            hideBackground = hideBackground,
                            context = ctx,
                            typefaceOverride = resolveFlexyTypeface()
                        )
                    }
                }
            )
        }.onFailure { XposedBridge.log("$TAG: draw hook failed: ${it.message}") }

        priorityFallbackActive.set(false)
        XposedBridge.log("$TAG: Directly hooked PixelBattery in ${cl.javaClass.simpleName}")
        onFlexyActivated()
        return true
    }

    /**
     * Checks whether Flexy is actively managing the status bar battery view either via its
     * view tag (`0x7f7f0a01`) or installed module package.
     */
    fun confirmFlexyInstalledOrTagged(context: Context?, target: Any?): Boolean {
        val directView = when {
            target is View -> target
            target is Drawable -> target.callback as? View
            else -> null
        }
        if (directView != null) {
            if (directView.getTag(FLEXY_HEIGHT_TAG) is Int) return true
            val parentView = directView.parent as? View
            if (parentView != null) {
                if (parentView.getTag(FLEXY_HEIGHT_TAG) is Int) return true
                val iconChild = runCatching {
                    XposedHelpers.getObjectField(parentView, "mBatteryIconView") as? View
                }.getOrNull()
                if (iconChild?.getTag(FLEXY_HEIGHT_TAG) is Int) return true
            }
        }

        val cached = cachedPkgInstalled
        if (cached != null) return cached

        val ctx = context ?: appContextRef.get() ?: return false
        val installed = runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(FLEXY_PKG, 0) != null
        }.getOrDefault(false)
        cachedPkgInstalled = installed
        return installed
    }

    fun markPriorityFallbackActive(onFlexyActivated: () -> Unit) {
        if (directHookInstalled.get()) return
        if (priorityFallbackActive.compareAndSet(false, true)) {
            XposedBridge.log("$TAG: Detected Flexy PixelStatusIcons short-circuit; activating renderer fallback")
            onFlexyActivated()
        }
    }

    private fun isLightTint(tint: Int): Boolean {
        val lum = 0.299f * Color.red(tint) + 0.587f * Color.green(tint) + 0.114f * Color.blue(tint)
        return lum > 128f
    }

    private fun getIntFieldOr(obj: Any, name: String, default: Int): Int {
        return runCatching { XposedHelpers.getIntField(obj, name) }.getOrDefault(default)
    }

    private fun getBooleanFieldOr(obj: Any, name: String, default: Boolean): Boolean {
        return runCatching { XposedHelpers.getBooleanField(obj, name) }.getOrDefault(default)
    }

    private fun resolveLegacyCharging(drawable: Any): Boolean {
        val state = runCatching { XposedHelpers.getObjectField(drawable, "batteryState") }.getOrNull()
            ?: return false
        return getBooleanFieldOr(state, "charging", false)
    }

    private fun resolveLegacyPowerSave(drawable: Any): Boolean {
        return getBooleanFieldOr(drawable, "powerSaveEnabled", false)
    }

    private fun resolveLegacyHideBackground(drawable: Any): Boolean {
        return getBooleanFieldOr(drawable, "notShowBatteryBackgroundSetting", false)
    }

    private fun resolveLegacyShowPercent(drawable: Any): Boolean {
        val hideBg = resolveLegacyHideBackground(drawable)
        if (!hideBg) return true
        if (getBooleanFieldOr(drawable, "showPercentSetting", false)) return true
        val cb = (drawable as? Drawable)?.callback as? View ?: return false
        var p = cb.parent
        var depth = 0
        while (p != null && depth++ < 4) {
            if (p.javaClass.name == "com.android.systemui.battery.BatteryMeterView") {
                val mode = getIntFieldOr(p, "mShowPercentMode", 0)
                return mode == 1 || mode == 3
            }
            p = p.parent
        }
        return false
    }

    private fun resolveLegacyTint(drawable: Any): Int {
        val iconTint = getIntFieldOr(drawable, "iconTint", 0)
        if (Color.alpha(iconTint) != 0) return iconTint
        val levelColor = getIntFieldOr(drawable, "batteryLevelColor", 0)
        if (Color.alpha(levelColor) != 0) return levelColor
        return Color.WHITE
    }

    fun computeLegacyWidthPx(
        drawable: Any,
        context: Context?,
        cfg: DecimalBatterySettings,
        heightOverride: Int = 0
    ): Int {
        val bounds = (drawable as? Drawable)?.bounds
        val h = when {
            heightOverride > 0 -> heightOverride
            bounds != null && bounds.height() > 0 -> bounds.height()
            else -> getIntFieldOr(drawable, "intrinsicHeight", 0)
        }
        if (h <= 0) return 0
        val ctx = context ?: appContextRef.get()
        val snap = FuelGaugeReader.readSnapshot(
            context = ctx,
            forceRefresh = false,
            fallbackCapMax = cfg.fallbackCapacityMax
        )
        return PixelStyleBatteryRenderer.computeWidthPx(
            heightPx = h,
            snap = snap,
            cfg = cfg,
            hideBackground = resolveLegacyHideBackground(drawable),
            charging = resolveLegacyCharging(drawable),
            powerSave = resolveLegacyPowerSave(drawable),
            showPercent = resolveLegacyShowPercent(drawable),
            context = ctx,
            typefaceOverride = resolveFlexyTypeface()
        )
    }

    fun drawLegacyFallback(
        drawable: Any,
        canvas: Canvas,
        context: Context?,
        cfg: DecimalBatterySettings
    ): Boolean {
        val hideBg = resolveLegacyHideBackground(drawable)
        val showPercent = resolveLegacyShowPercent(drawable)
        // If Flexy is hiding both background and percentage (pure icon-only), let Flexy render it
        if (!showPercent && !hideBg) return false

        val bounds = (drawable as? Drawable)?.bounds ?: return false
        if (bounds.isEmpty) return true

        val ctx = context ?: appContextRef.get()
        val snap = FuelGaugeReader.readSnapshot(
            context = ctx,
            forceRefresh = false,
            fallbackCapMax = cfg.fallbackCapacityMax
        )
        val tint = resolveLegacyTint(drawable)
        PixelStyleBatteryRenderer.draw(
            canvas = canvas,
            bounds = bounds,
            snap = snap,
            cfg = cfg,
            charging = resolveLegacyCharging(drawable),
            powerSave = resolveLegacyPowerSave(drawable),
            tint = tint,
            darkTheme = isLightTint(tint),
            showPercent = showPercent,
            hideBackground = hideBg,
            context = ctx,
            typefaceOverride = resolveFlexyTypeface()
        )
        return true
    }

    private fun isShadeLayoutState(layoutState: Any): Boolean {
        val cls = shadeCtxClass ?: return false
        return runCatching {
            XposedHelpers.callStaticMethod(cls, "isShade", layoutState) as? Boolean ?: false
        }.getOrDefault(false)
    }

    fun computeComposeWidthPx(
        layoutState: Any,
        context: Context?,
        cfg: DecimalBatterySettings
    ): Int {
        val totalH = getIntFieldOr(layoutState, "totalHeightPx", 0)
        if (totalH <= 0) return 0
        val ctx = context ?: appContextRef.get()
        val snap = FuelGaugeReader.readSnapshot(
            context = ctx,
            forceRefresh = false,
            fallbackCapMax = cfg.fallbackCapacityMax
        )
        val charging = getBooleanFieldOr(layoutState, "isCharging", false)
        val powerSave = isPowerSave(ctx)
        val tf = resolveFlexyTypeface()

        if (isDirectHookActive() && isIconOnlyMode()) {
            val iconUnits = PixelStyleBatteryRenderer.computeWidthPx(
                heightPx = totalH,
                snap = snap,
                cfg = cfg,
                hideBackground = false,
                charging = charging,
                powerSave = powerSave,
                showPercent = false,
                context = ctx,
                typefaceOverride = tf
            )
            if (!isShadeLayoutState(layoutState)) {
                return iconUnits
            }
            val textUnits = PixelStyleBatteryRenderer.computeTextOnlyWidthUnits(
                snap = snap,
                cfg = cfg,
                hasAttribution = false,
                context = ctx,
                typefaceOverride = tf
            )
            val textPx = (textUnits * totalH / PixelStyleBatteryRenderer.VIRTUAL_HEIGHT).roundToInt()
            val gapPx = (2.0f * totalH / PixelStyleBatteryRenderer.VIRTUAL_HEIGHT).roundToInt()
            return (iconUnits + textPx + gapPx).coerceAtLeast(1)
        }

        val showBg = getBooleanFieldOr(layoutState, "shouldShowBackground", true)
        val hideBg = !showBg
        val showPercent = showBg ||
            getBooleanFieldOr(layoutState, "shouldShowPercentageIcon", false) ||
            getBooleanFieldOr(layoutState, "shouldShowText", false)
        return PixelStyleBatteryRenderer.computeWidthPx(
            heightPx = totalH,
            snap = snap,
            cfg = cfg,
            hideBackground = hideBg,
            charging = charging,
            powerSave = powerSave,
            showPercent = showPercent,
            context = ctx,
            typefaceOverride = tf
        )
    }

    private fun isPowerSave(context: Context?): Boolean {
        val pm = runCatching {
            context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }.getOrNull() ?: return false
        return runCatching { pm.isPowerSaveMode }.getOrDefault(false)
    }

    @Volatile
    private var getDrawContextMethod: Method? = null
    @Volatile
    private var getCanvasMethod: Method? = null

    private fun extractNativeCanvas(drawScope: Any?): Canvas? {
        if (drawScope == null) return null
        return runCatching {
            val gdc = getDrawContextMethod ?: drawScope.javaClass.getMethod("getDrawContext").also {
                getDrawContextMethod = it
            }
            val drawContext = gdc.invoke(drawScope) ?: return null
            val gc = getCanvasMethod ?: drawContext.javaClass.getMethod("getCanvas").also {
                getCanvasMethod = it
            }
            val composeCanvas = gc.invoke(drawContext) ?: return null
            XposedHelpers.getObjectField(composeCanvas, "internalCanvas") as? Canvas
        }.getOrNull()
    }

    fun drawComposeFallback(
        drawScope: Any?,
        layoutState: Any,
        context: Context?,
        cfg: DecimalBatterySettings
    ): Boolean {
        val showBg = getBooleanFieldOr(layoutState, "shouldShowBackground", true)
        val hideBg = !showBg
        val showPercent = showBg ||
            getBooleanFieldOr(layoutState, "shouldShowPercentageIcon", false) ||
            getBooleanFieldOr(layoutState, "shouldShowText", false)
        if (!showPercent && !hideBg) return false

        val totalW = getIntFieldOr(layoutState, "totalWidthPx", 0)
        val totalH = getIntFieldOr(layoutState, "totalHeightPx", 0)
        if (totalW <= 0 || totalH <= 0) return false

        val canvas = extractNativeCanvas(drawScope) ?: return false
        val charging = getBooleanFieldOr(layoutState, "isCharging", false)
        val rawTint = if (showBg) {
            getIntFieldOr(layoutState, "frameColor", Color.WHITE)
        } else {
            getIntFieldOr(layoutState, "textColor", Color.WHITE)
        }
        val tint = Color.rgb(Color.red(rawTint), Color.green(rawTint), Color.blue(rawTint))
        val ctx = context ?: appContextRef.get()
        val snap = FuelGaugeReader.readSnapshot(
            context = ctx,
            forceRefresh = false,
            fallbackCapMax = cfg.fallbackCapacityMax
        )

        PixelStyleBatteryRenderer.draw(
            canvas = canvas,
            bounds = Rect(0, 0, totalW, totalH),
            snap = snap,
            cfg = cfg,
            charging = charging,
            powerSave = isPowerSave(ctx),
            tint = tint,
            darkTheme = isLightTint(tint),
            showPercent = showPercent,
            hideBackground = hideBg,
            context = ctx,
            typefaceOverride = resolveFlexyTypeface()
        )
        return true
    }
}
