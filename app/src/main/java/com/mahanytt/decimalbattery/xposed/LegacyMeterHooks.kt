package com.mahanytt.decimalbattery.xposed

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.mahanytt.decimalbattery.core.BatteryFormat
import com.mahanytt.decimalbattery.core.BatterySnapshot
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.number
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * One UI 7 / 8 / 8.5 `SamsungBatteryMeterDrawable` + `BatteryMeterView`, still used by some
 * surfaces on One UI 9.
 *
 * The drawable paints an integer, then optionally an icon beside it. These hooks swap the number
 * for the decimal one, widen the drawable to fit and keep the icon next to it.
 */
internal object LegacyMeterHooks {
    private const val TAG = "DecimalBattery[Meter]"

    private var context: () -> Context? = { null }
    private var onContext: (Context?) -> Unit = {}
    private var onConfigChanged: () -> Unit = {}

    private val drawables = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val meterViews = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    // Active only while SamsungBatteryMeterDrawable.draw(Canvas) runs on the current thread.
    private val activeDrawable = ThreadLocal<Any?>()
    private val activeText = ThreadLocal<String?>()
    private val savedTextSize = ThreadLocal<Float?>()
    private val savedCanvasTextSize = ThreadLocal<Float?>()
    private val enteredStock = ThreadLocal<Boolean?>()
    private val canvasHooked = AtomicBoolean(false)

    @Volatile
    private var iconWidthDimenId = -1

    fun init(
        cl: ClassLoader,
        context: () -> Context?,
        onContext: (Context?) -> Unit,
        onConfigChanged: () -> Unit
    ) {
        this.context = context
        this.onContext = onContext
        this.onConfigChanged = onConfigChanged
        runCatching {
            val drawableCls = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.SamsungBatteryMeterDrawable", cl
            ) ?: return
            hookLifecycle(drawableCls)
            hookSize(drawableCls)
            hookDraw(drawableCls)
            hookText(drawableCls)
            hookIcon(drawableCls)
            XposedHelpers.findClassIfExists("com.android.systemui.battery.BatteryMeterView", cl)
                ?.let(::hookMeterView)
            XposedBridge.log("$TAG: Hooked SamsungBatteryMeterDrawable & BatteryMeterView")
        }.onFailure {
            XposedBridge.log("$TAG: hook failed: ${it.message}")
        }
    }

    /** Main thread. Redraws every live meter, resizing it first when its width may differ. */
    fun refresh(relayout: Boolean) {
        val resize = relayout && !FlexyPixelBatteryBridge.isFlexyActive()
        synchronized(drawables) {
            for (drawable in drawables) runCatching {
                if (resize) XposedHelpers.callMethod(drawable, "resizeDrawable")
                XposedHelpers.callMethod(drawable, "postInvalidate")
                val host = (drawable as? Drawable)?.callback as? View ?: return@runCatching
                if (relayout) host.requestLayout()
                host.invalidate()
            }
        }
        synchronized(meterViews) {
            for (view in meterViews) runCatching {
                if (relayout) {
                    runCatching { XposedHelpers.callMethod(view, "scaleBatteryMeterViewsLegacy") }
                        .onFailure { runCatching { XposedHelpers.callMethod(view, "scaleBatteryMeterViews") } }
                    (view as? View)?.requestLayout()
                }
                runCatching { (XposedHelpers.getObjectField(view, "mBatteryIconView") as? View)?.invalidate() }
                (view as? View)?.invalidate()
            }
        }
    }

    // --- Reading the drawable ---------------------------------------------------------------

    private fun contextOf(drawable: Any): Context? =
        runCatching { XposedHelpers.getObjectField(drawable, "context") as? Context }.getOrNull() ?: context()

    private fun textPaintOf(drawable: Any): Paint? =
        runCatching { XposedHelpers.getObjectField(drawable, "textPaint") as? Paint }.getOrNull()

    private fun hidesBackground(drawable: Any) =
        getBooleanFieldOr(drawable, "notShowBatteryBackgroundSetting", false)

    private fun showsPercent(drawable: Any) = getBooleanFieldOr(drawable, "showPercentSetting", true)

    private fun isRtl(drawable: Any) = callBooleanOr(drawable, "isRtl", false)

    private fun iconGap(drawable: Any, height: Int, share: Float) =
        getIntFieldOr(drawable, "icongap", (height * share).roundToInt()).coerceAtLeast(3)

    /** The font size draw() is about to use, before any scaling of ours. */
    private fun stockFontSize(drawable: Any, height: Int): Float {
        val field = when {
            hidesBackground(drawable) -> "fontSizeWithoutBackground"
            getBooleanFieldOr(drawable, "enableBaseLineAdjustment", false) -> "fontSizeRounded"
            else -> "fontSize"
        }
        return getFloatFieldOr(drawable, field, 0f).takeIf { it > 0f }
            ?: getFloatFieldOr(drawable, "fontSize", 0f).takeIf { it > 0f }
            ?: (height * 0.78f)
    }

    /**
     * Whether an icon sits next to the number: bolt, protection, power saving, "%" or the "!".
     *
     * `shouldDrawIcon()` leaves the "!" out, and its own flag `showWarningText` is only refreshed
     * inside draw(), after the drawable was sized. The level tells us in time.
     */
    private fun hasIcon(drawable: Any): Boolean {
        if (callBooleanOr(drawable, "shouldDrawIcon", false)) return true
        if (getBooleanFieldOr(drawable, "showWarningText", false)) return true
        if (XposedHelpers.findFieldIfExists(drawable.javaClass, "showWarningText") == null) return false
        val level = runCatching { XposedHelpers.callMethod(drawable, "getBatteryLevel") as Int }.getOrDefault(-1)
        return level in 0..BatterySnapshot.CRITICAL_LEVEL
    }

    private fun iconWidth(drawable: Any, height: Int): Int {
        contextOf(drawable)?.resources?.let { res ->
            if (iconWidthDimenId == -1) {
                iconWidthDimenId = runCatching {
                    res.getIdentifier("drawable_icon_width_battery_percent_on", "dimen", "com.android.systemui")
                }.getOrDefault(0)
            }
            if (iconWidthDimenId != 0) {
                val px = runCatching { res.getDimensionPixelSize(iconWidthDimenId) }.getOrDefault(0)
                if (px > 0) return px
            }
        }
        return (height * 0.34f).roundToInt().coerceAtLeast(6)
    }

    // --- Geometry -----------------------------------------------------------------------------

    private fun decimalWidth(drawable: Any, stockWidth: Int, height: Int, cfg: DecimalBatterySettings): Int {
        if (!showsPercent(drawable)) return stockWidth
        val hideBackground = hidesBackground(drawable)
        val number = cfg.number(cfg.snapshot(contextOf(drawable)).percent)
        val template = BatteryFormat.widthTemplate(number) + if (hideBackground) "%" else ""
        val textWidth = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = textPaintOf(drawable)?.typeface ?: Typeface.DEFAULT_BOLD
            textSize = stockFontSize(drawable, height) * (cfg.pillTextScalePct / 100f)
        }.measureText(template)
        val boost = cfg.pillWidthBoostPct / 100f
        val hasIcon = hasIcon(drawable)

        if (hideBackground) {
            val icon = if (hasIcon) iconWidth(drawable, height) + iconGap(drawable, height, 0.12f) else 0
            val needed = textWidth + icon + height * 0.16f
            return (needed * (1f + boost)).roundToInt().coerceAtLeast((textWidth + icon + 4f).roundToInt())
        }
        if (!hasIcon) {
            val needed = textWidth + (height * 0.24f).roundToInt().coerceAtLeast(6) * 2f
            return (needed * (1f + boost)).roundToInt().coerceAtLeast((textWidth + 8f).roundToInt())
        }
        val content = iconWidth(drawable, height) + iconGap(drawable, height, 0.13f) + textWidth
        val leading = (height * 0.18f).roundToInt().coerceAtLeast(4)
        val trailing = (height * 0.20f).roundToInt().coerceAtLeast(leading)
        val needed = leading + content + trailing
        return (needed * (1f + boost)).roundToInt().coerceAtLeast((content + 9f).roundToInt())
    }

    /** Left edge of the icon and centre of the number when both are centred in the pill as one block. */
    private class Block(val iconLeft: Float, val textCenter: Float)

    /** Null without a background: there the text is left aligned and stock positions already fit. */
    private fun blockIn(drawable: Any, textWidth: Float): Block? {
        val width = getIntFieldOr(drawable, "intrinsicWidth", 0)
        val height = getIntFieldOr(drawable, "intrinsicHeight", 0)
        if (width <= 0 || height <= 0 || hidesBackground(drawable) || !showsPercent(drawable)) return null
        if (!hasIcon(drawable)) return Block(0f, width / 2f)
        val icon = iconWidth(drawable, height)
        val gap = iconGap(drawable, height, 0.13f)
        val start = ((width - (icon + gap + textWidth)) / 2f).coerceAtLeast(3f)
        return if (isRtl(drawable)) {
            Block(iconLeft = start + textWidth + gap, textCenter = start + textWidth / 2f)
        } else {
            Block(iconLeft = start, textCenter = start + icon + gap + textWidth / 2f)
        }
    }

    // --- Hooks --------------------------------------------------------------------------------

    private fun hookLifecycle(drawableCls: Class<*>) {
        XposedBridge.hookAllConstructors(drawableCls, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                hookCanvasOnce()
                synchronized(drawables) { drawables.add(param.thisObject) }
                onContext((param.args.firstOrNull() as? Context)?.applicationContext)
            }
        })
    }

    private fun hookSize(drawableCls: Class<*>) {
        XposedBridge.hookAllMethods(drawableCls, "resizeDrawable", object : XC_MethodHook(PRIORITY_HIGHEST) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val cfg = XposedConfig.get()
                if (!cfg.enabled || !cfg.statusBarEnabled || FlexyPixelBatteryBridge.isFlexyActive()) return
                val drawable = param.thisObject as? Drawable ?: return
                val width = getIntFieldOr(drawable, "intrinsicWidth", 0)
                val height = getIntFieldOr(drawable, "intrinsicHeight", 0)
                if (width <= 0 || height <= 0) return
                val newWidth = decimalWidth(drawable, width, height, cfg)
                XposedHelpers.setIntField(drawable, "intrinsicWidth", newWidth)
                drawable.setBounds(0, 0, newWidth, height)
            }
        })

        // Flexy draws at its own size when it runs in priority fallback mode.
        runCatching {
            XposedHelpers.findAndHookMethod(drawableCls, "getIntrinsicWidth", object : XC_MethodHook(PRIORITY_HIGHEST) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!FlexyPixelBatteryBridge.isPriorityFallbackActive()) return
                    val cfg = XposedConfig.get()
                    if (!cfg.enabled || !cfg.statusBarEnabled) return
                    val width = FlexyPixelBatteryBridge.computeLegacyWidthPx(param.thisObject ?: return, context(), cfg)
                    if (width > 0) param.result = width
                }
            })
        }
    }

    private fun hookDraw(drawableCls: Class<*>) {
        XposedBridge.hookAllMethods(drawableCls, "draw", object : XC_MethodHook(PRIORITY_HIGHEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cfg = XposedConfig.get()
                if (!cfg.enabled || !cfg.statusBarEnabled) return
                if (FlexyPixelBatteryBridge.isDirectHookActive()) return
                val self = param.thisObject ?: return
                val canvas = param.args.firstOrNull() as? Canvas ?: return
                if (FlexyPixelBatteryBridge.isPriorityFallbackActive() &&
                    FlexyPixelBatteryBridge.drawLegacyFallback(self, canvas, context(), cfg)
                ) {
                    param.result = null
                    return
                }
                hookCanvasOnce()
                enteredStock.set(false)
                activeDrawable.set(self)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val self = param.thisObject
                savedTextSize.get()?.let { size ->
                    savedTextSize.remove()
                    self?.let(::textPaintOf)?.textSize = size
                }
                activeText.remove()
                activeDrawable.remove()

                if (!FlexyPixelBatteryBridge.isFlexyActive() && enteredStock.get() == false &&
                    FlexyPixelBatteryBridge.confirmFlexyInstalledOrTagged(context(), self)
                ) {
                    FlexyPixelBatteryBridge.markPriorityFallbackActive(onConfigChanged)
                }
                enteredStock.remove()
            }
        })

        // Runs last. If another module (Flexy) replaces the draw call, this never executes.
        XposedBridge.hookAllMethods(drawableCls, "draw", object : XC_MethodHook(PRIORITY_LOWEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                enteredStock.set(true)
            }
        })
    }

    private fun hookText(drawableCls: Class<*>) {
        // draw() measures the number here first, which is the moment to swap it and scale the paint.
        runCatching {
            XposedHelpers.findAndHookMethod(
                drawableCls, "getTextBounds", String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = activeDrawable.get() ?: return
                        if (param.thisObject !== drawable) return
                        val suffix = levelSuffix(param.args.firstOrNull() as? String ?: return) ?: return
                        val cfg = XposedConfig.get()
                        val text = cfg.number(cfg.snapshot(contextOf(drawable)).percent) + suffix
                        param.args[0] = text
                        activeText.set(text)

                        val paint = textPaintOf(drawable) ?: return
                        val stockSize = savedTextSize.get() ?: paint.textSize.also(savedTextSize::set)
                        paint.textSize = stockSize * textScale(cfg)

                        val width = getIntFieldOr(drawable, "intrinsicWidth", 0)
                        val height = getIntFieldOr(drawable, "intrinsicHeight", 0)
                        if (width <= 0 || height <= 0) return
                        val reserved = if (hasIcon(drawable)) {
                            iconWidth(drawable, height) + iconGap(drawable, height, 0.13f) + 6f
                        } else {
                            8f
                        }
                        val available = (width - reserved).coerceAtLeast(12f)
                        val measured = paint.measureText(text)
                        if (measured > available) paint.textSize *= (available / measured) * 0.96f
                        syncMeasuredWidth(drawable, paint.measureText(text))
                    }
                }
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                drawableCls, "getTextOriginX", Rect::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val drawable = activeDrawable.get() ?: return
                        if (param.thisObject !== drawable) return
                        val textWidth = textPaintOf(drawable)?.measureText(activeText.get() ?: return) ?: return
                        // draw() places the icon relative to this field right afterwards.
                        syncMeasuredWidth(drawable, textWidth)
                        blockIn(drawable, textWidth)?.let { param.result = it.textCenter }
                    }
                }
            )
        }
    }

    private fun hookIcon(drawableCls: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(drawableCls, "getChargingIconBounds", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val drawable = activeDrawable.get() ?: return
                    if (param.thisObject !== drawable) return
                    val bounds = param.result as? Rect ?: return
                    val textWidth = textPaintOf(drawable)?.measureText(activeText.get() ?: return) ?: return
                    val block = blockIn(drawable, textWidth) ?: return
                    bounds.offsetTo(block.iconLeft.roundToInt(), bounds.top)
                }
            })
        }
    }

    private fun textScale(cfg: DecimalBatterySettings) =
        (cfg.pillTextScalePct / 100f) * (if (cfg.decimalPlaces >= 2) 0.92f else 1.0f)

    private fun syncMeasuredWidth(drawable: Any, width: Float) {
        runCatching { XposedHelpers.setFloatField(drawable, "textMeasuredWidth", width) }
    }

    /** "" or "%" when [text] is a plain battery level, null for anything else. */
    private fun levelSuffix(text: String): String? {
        val trimmed = text.trim()
        val suffix = if (trimmed.endsWith("%")) "%" else ""
        val digits = trimmed.removeSuffix("%").trimEnd()
        return suffix.takeIf { digits.isNotEmpty() && digits.all(Character::isDigit) }
    }

    /** Canvas.drawText is a hot path, so it is only hooked once a legacy drawable exists. */
    private fun hookCanvasOnce() {
        if (!canvasHooked.compareAndSet(false, true)) return
        runCatching {
            XposedHelpers.findAndHookMethod(
                Canvas::class.java, "drawText",
                String::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Paint::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = activeDrawable.get() ?: return
                        val suffix = levelSuffix(param.args[0] as? String ?: return) ?: return
                        val cfg = XposedConfig.get()
                        val text = activeText.get()?.takeIf { it.endsWith("%") == suffix.isNotEmpty() }
                            ?: (cfg.number(cfg.snapshot(context()).percent) + suffix)
                        param.args[0] = text

                        // Builds without getTextBounds(String) still need the paint scaled here.
                        if (savedTextSize.get() != null) return
                        val paint = param.args[3] as? Paint ?: return
                        savedCanvasTextSize.set(paint.textSize)
                        paint.textSize *= textScale(cfg)
                        val available = (getIntFieldOr(drawable, "intrinsicWidth", 0) * 0.84f).coerceAtLeast(16f)
                        val measured = paint.measureText(text)
                        if (measured > available) paint.textSize *= (available / measured) * 0.96f
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        val size = savedCanvasTextSize.get() ?: return
                        savedCanvasTextSize.remove()
                        (param.args[3] as? Paint)?.textSize = size
                    }
                }
            )
        }.onFailure {
            canvasHooked.set(false)
            XposedBridge.log("$TAG: Canvas.drawText hook failed: ${it.message}")
        }
    }

    /** Keeps the ImageView that hosts the drawable as wide as the drawable itself. */
    private fun hookMeterView(meterViewCls: Class<*>) {
        XposedBridge.hookAllConstructors(meterViewCls, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject ?: return
                synchronized(meterViews) { meterViews.add(view) }
                onContext((view as? View)?.context?.applicationContext)
            }
        })

        val resizeHost = object : XC_MethodHook(PRIORITY_HIGHEST) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject ?: return
                val cfg = XposedConfig.get()
                if (!cfg.enabled || !cfg.statusBarEnabled) return
                // Flexy already sized the view through our hooked PixelBattery.widthDp / textUnits.
                if (FlexyPixelBatteryBridge.isDirectHookActive()) return
                val iconView = runCatching {
                    XposedHelpers.getObjectField(view, "mBatteryIconView") as? ImageView
                }.getOrNull() ?: return
                val drawable = runCatching {
                    XposedHelpers.getObjectField(view, "mSamsungDrawable")
                }.getOrNull() ?: return
                val params = iconView.layoutParams as? ViewGroup.MarginLayoutParams ?: return

                val flexyHeight = iconView.getTag(FlexyPixelBatteryBridge.FLEXY_HEIGHT_TAG) as? Int
                val width = if (flexyHeight != null || FlexyPixelBatteryBridge.isPriorityFallbackActive()) {
                    FlexyPixelBatteryBridge.computeLegacyWidthPx(
                        drawable = drawable,
                        context = iconView.context ?: context(),
                        cfg = cfg,
                        heightOverride = flexyHeight ?: (params.height - 2).coerceAtLeast(1)
                    )
                } else {
                    val ratio = getFloatFieldOr(view, "mRatio", 1f).coerceAtLeast(0.5f)
                    (getIntFieldOr(drawable, "intrinsicWidth", 0) * ratio).roundToInt()
                }
                if (width > 0 && params.width != width) {
                    params.width = width
                    iconView.layoutParams = params
                }
            }
        }
        for (name in arrayOf("scaleBatteryMeterViewsLegacy", "scaleBatteryMeterViews")) {
            if (meterViewCls.declaredMethods.any { it.name == name }) {
                XposedBridge.hookAllMethods(meterViewCls, name, resizeHost)
            }
        }
    }
}
