package com.mahanytt.decimalbattery.xposed

import android.content.Context
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import com.mahanytt.decimalbattery.core.BatteryFormat
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.XposedConfig
import com.mahanytt.decimalbattery.core.number
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/**
 * One UI 8.5 / 9 Compose battery pill in the status bar, Quick Settings header and lock screen.
 *
 * One UI computes a `BatteryLayoutState` for the integer level, measures the pill from it and
 * draws number and icon from a Canvas lambda. These hooks keep the stock metrics per state object
 * and rewrite them for the decimal number before measuring and drawing.
 *
 * `shouldShowText` is always true there. `shouldShowWarningText`, set at 4% and below while off
 * the charger, only picks the "!" as the icon next to the number, so it needs no special case:
 * the "!" takes the same slot as the charging bolt.
 */
internal object ComposePillHooks {
    private const val TAG = "DecimalBattery[Pill]"
    private const val LAYOUT_STATE = "com.android.systemui.battery.BatteryLayoutState"

    private var context: () -> Context? = { null }
    private var onBound: (Context?) -> Unit = {}
    private var onConfigChanged: () -> Unit = {}

    private val views = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** MutableState<Int> pair living in SystemUI's own Compose runtime. */
    private class ComposeSignals(cl: ClassLoader) {
        private val getValue: Method
        private val setValue: Method
        private val drawState: Any
        private val layoutState: Any
        private var version = 0

        init {
            val snapshotState = XposedHelpers.findClass("androidx.compose.runtime.SnapshotStateKt", cl)
            val policy = XposedHelpers.callStaticMethod(snapshotState, "structuralEqualityPolicy")
            fun newState(): Any = XposedHelpers.callStaticMethod(snapshotState, "mutableStateOf", 0, policy)
            drawState = newState()
            layoutState = newState()
            getValue = XposedHelpers.findClass("androidx.compose.runtime.State", cl).getMethod("getValue")
            setValue = XposedHelpers.findClass("androidx.compose.runtime.MutableState", cl)
                .getMethod("setValue", Any::class.java)
        }

        // Applies state writes right away instead of waiting for Compose's next global snapshot.
        private val snapshotCompanion: Any? = runCatching {
            val snapshot = XposedHelpers.findClass("androidx.compose.runtime.snapshots.Snapshot", cl)
            XposedHelpers.getStaticObjectField(snapshot, "Companion")
        }.getOrNull()
        private val sendApplyNotifications: Method? = runCatching {
            snapshotCompanion?.javaClass?.getMethod("sendApplyNotifications")
        }.getOrNull()

        fun observeDraw() = observe(drawState)
        fun observeLayout() = observe(layoutState)

        private fun observe(state: Any) {
            try {
                getValue.invoke(state)
            } catch (_: Throwable) {
            }
        }

        fun notifyChanged(relayout: Boolean) {
            version++
            setValue.invoke(drawState, version)
            if (relayout) setValue.invoke(layoutState, version)
            snapshotCompanion?.let { sendApplyNotifications?.invoke(it) }
        }
    }

    /** Reflection handles for BatteryLayoutState, looked up once because draws read many of them. */
    private class StateFields(cls: Class<*>) {
        private val fields = HashMap<String, Field?>()

        init {
            for (name in arrayOf(
                "displayLevel", "shouldShowIcon", "shouldShowText", "shouldShowBackground", "isRtl",
                "totalWidthPx", "totalHeightPx", "iconWidthPx", "textFontSizePx", "iconOffsetX",
                "textOffsetX", "textBaselineY"
            )) fields[name] = XposedHelpers.findFieldIfExists(cls, name)
        }

        private fun int(state: Any, name: String, default: Int) = fields[name]?.getInt(state) ?: default
        private fun float(state: Any, name: String, default: Float) = fields[name]?.getFloat(state) ?: default
        private fun boolean(state: Any, name: String, default: Boolean) = fields[name]?.getBoolean(state) ?: default

        private val totalWidth = fields["totalWidthPx"]
        private val fontSize = fields["textFontSizePx"]
        private val iconOffsetX = fields["iconOffsetX"]
        private val textOffsetX = fields["textOffsetX"]
        private val textBaselineY = fields["textBaselineY"]

        fun showsText(state: Any) = boolean(state, "shouldShowText", false)

        fun read(state: Any): StockPill? {
            val width = int(state, "totalWidthPx", 0)
            val height = int(state, "totalHeightPx", 0)
            if (width <= 0 || height <= 0) return null
            return StockPill(
                displayLevel = int(state, "displayLevel", 50),
                showIcon = boolean(state, "shouldShowIcon", false),
                showBackground = boolean(state, "shouldShowBackground", true),
                isRtl = boolean(state, "isRtl", false),
                width = width,
                height = height,
                iconWidth = int(state, "iconWidthPx", 0),
                fontSize = float(state, "textFontSizePx", 0f).takeIf { it > 0f } ?: (height * 0.55f),
                iconOffsetX = int(state, "iconOffsetX", 0),
                textOffsetX = int(state, "textOffsetX", 0),
                textBaselineY = float(state, "textBaselineY", height * 0.72f)
            )
        }

        fun write(state: Any, layout: PillLayout) {
            totalWidth?.setInt(state, layout.width)
            fontSize?.setFloat(state, layout.fontSize)
            iconOffsetX?.setInt(state, layout.iconOffsetX)
            textOffsetX?.setInt(state, layout.textOffsetX)
            textBaselineY?.setFloat(state, layout.textBaselineY)
        }

        fun writeWidth(state: Any, width: Int) {
            totalWidth?.setInt(state, width)
        }
    }

    /** Stock metrics of one state object plus the last layout computed from them. */
    private class PillEntry(val stock: StockPill) {
        private val stockLayout = PillGeometry.stock(stock)
        private var layout = stockLayout
        private var layoutConfig: DecimalBatterySettings? = null
        private var layoutTemplate: String? = null

        fun layoutFor(cfg: DecimalBatterySettings, number: String): PillLayout {
            if (!cfg.enabled || !cfg.statusBarEnabled) return stockLayout
            val template = BatteryFormat.widthTemplate(number)
            if (cfg !== layoutConfig || template != layoutTemplate) {
                layout = measure(stock, cfg, template)
                layoutConfig = cfg
                layoutTemplate = template
            }
            return layout
        }
    }

    private val entries = WeakIdentityMap<Any, PillEntry>()

    @Volatile
    private var signals: ComposeSignals? = null
    private lateinit var fields: StateFields

    private val measureTypeface: Typeface by lazy {
        runCatching {
            Typeface.create(Typeface.create("sec", Typeface.NORMAL), 600, false)
        }.getOrElse {
            Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    private fun measure(stock: StockPill, cfg: DecimalBatterySettings, template: String): PillLayout {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = measureTypeface }
        paint.textSize = stock.fontSize
        val stockTextWidth = paint.measureText(stock.displayLevel.toString())
        val fontSize = stock.fontSize * (cfg.pillTextScalePct / 100f)
        paint.textSize = fontSize
        // Centre on the digits alone; a decimal comma hangs below them and would push them up.
        val digit = Rect().also { paint.getTextBounds("8", 0, 1, it) }
        return PillGeometry.decimal(
            pill = stock,
            fontSize = fontSize,
            textWidth = paint.measureText(template),
            stockTextWidth = stockTextWidth,
            digitCenterY = digit.exactCenterY(),
            widthBoostPct = cfg.pillWidthBoostPct
        )
    }

    fun init(
        cl: ClassLoader,
        context: () -> Context?,
        onBound: (Context?) -> Unit,
        onConfigChanged: () -> Unit
    ): Boolean {
        val stateCls = XposedHelpers.findClassIfExists(LAYOUT_STATE, cl) ?: return false
        this.context = context
        this.onBound = onBound
        this.onConfigChanged = onConfigChanged
        fields = StateFields(stateCls)
        signals = runCatching { ComposeSignals(cl) }
            .onFailure { XposedBridge.log("$TAG: Compose signals unavailable: ${it.message}") }
            .getOrNull()

        step("SamsungBatteryViewBinder.bind") { hookBinder(cl) }
        step("BatteryLayoutState") { hookLayoutState(stateCls) }
        step("SamsungBatteryMeasurePolicy") { hookMeasurePolicy(cl) }
        step("battery composables") { hookComposables(cl) }
        step("Canvas draw lambda") { hookDrawLambda(cl, stateCls) }
        return true
    }

    private inline fun step(name: String, hook: () -> Boolean) {
        runCatching(hook)
            .onSuccess { XposedBridge.log("$TAG: ${if (it) "Hooked" else "WARNING - not found:"} $name") }
            .onFailure { XposedBridge.log("$TAG: $name hook failed: ${it.message}") }
    }

    /** Main thread. Redraws the pills, and measures them again when their size may differ. */
    fun refresh(relayout: Boolean) {
        runCatching { signals?.notifyChanged(relayout) }
            .onFailure { XposedBridge.log("$TAG: state update failed: ${it.message}") }
        synchronized(views) {
            for (view in views) {
                if (relayout) {
                    view.requestLayout()
                    (view.parent as? View)?.requestLayout()
                }
                invalidateTree(view)
            }
        }
    }

    private fun invalidateTree(view: View) {
        view.invalidate()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) invalidateTree(view.getChildAt(i))
        }
    }

    private fun currentNumber(cfg: DecimalBatterySettings): String =
        cfg.number(cfg.snapshot(context()).percent)

    private fun hookBinder(cl: ClassLoader): Boolean {
        val binder = XposedHelpers.findClassIfExists("com.android.systemui.battery.SamsungBatteryViewBinder", cl)
            ?: return false
        return XposedBridge.hookAllMethods(binder, "bind", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.args.firstOrNull() as? View ?: return
                synchronized(views) { views.add(view) }
                onBound(view.context?.applicationContext)
            }
        }).isNotEmpty()
    }

    private fun hookLayoutState(stateCls: Class<*>): Boolean {
        // PRIORITY_HIGHEST runs our "after" last, once other modules are done with the object.
        return XposedBridge.hookAllConstructors(stateCls, object : XC_MethodHook(PRIORITY_HIGHEST) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val lastParam = (param.method as? Constructor<*>)?.parameterTypes?.lastOrNull()
                if (lastParam?.name == "kotlin.jvm.internal.DefaultConstructorMarker") return
                val state = param.thisObject ?: return
                if (entries[state] != null || !fields.showsText(state)) return
                val entry = PillEntry(fields.read(state) ?: return)
                entries[state] = entry

                val cfg = XposedConfig.get()
                when {
                    // Flexy already sized the pill through our hooked PixelBattery.widthDp / textUnits.
                    FlexyPixelBatteryBridge.isDirectHookActive() -> Unit
                    FlexyPixelBatteryBridge.isPriorityFallbackActive() -> applyFlexyWidth(state, cfg)
                    else -> fields.write(state, entry.layoutFor(cfg, currentNumber(cfg)))
                }
            }
        }).isNotEmpty()
    }

    private fun applyFlexyWidth(state: Any, cfg: DecimalBatterySettings) {
        if (!cfg.enabled || !cfg.statusBarEnabled) return
        val width = FlexyPixelBatteryBridge.computeComposeWidthPx(state, context(), cfg)
        if (width > 0) fields.writeWidth(state, width)
    }

    private fun hookMeasurePolicy(cl: ClassLoader): Boolean {
        val policy = XposedHelpers.findClassIfExists("com.android.systemui.battery.SamsungBatteryMeasurePolicy", cl)
            ?: return false
        val methods = policy.declaredMethods.filter { it.name.startsWith("measure") }
        for (method in methods) {
            // PRIORITY_LOWEST runs after Flexy's own measure hook.
            XposedBridge.hookMethod(method, object : XC_MethodHook(PRIORITY_LOWEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    signals?.observeLayout()
                    val cfg = XposedConfig.get()
                    val state = runCatching {
                        XposedHelpers.getObjectField(param.thisObject, "state")
                    }.getOrNull() ?: return
                    if (FlexyPixelBatteryBridge.isFlexyActive()) {
                        applyFlexyWidth(state, cfg)
                        return
                    }
                    val entry = entries[state] ?: return
                    fields.write(state, entry.layoutFor(cfg, currentNumber(cfg)))
                }
            })
        }
        return methods.isNotEmpty()
    }

    private fun hookComposables(cl: ClassLoader): Boolean {
        var hooked = false
        XposedHelpers.findClassIfExists("com.android.systemui.battery.SamsungBatteryKt", cl)?.let {
            XposedBridge.hookAllMethods(it, "SamsungBattery", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    signals?.observeLayout()
                }
            })
            hooked = true
        }
        XposedHelpers.findClassIfExists("com.android.systemui.battery.view.SamsungBatteryComposeViewKt", cl)?.let {
            XposedBridge.hookAllMethods(it, "SamsungBatteryComposeView", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    signals?.observeDraw()
                }
            })
            hooked = true
        }
        return hooked
    }

    private fun hookDrawLambda(cl: ClassLoader, stateCls: Class<*>): Boolean {
        var hooked = false
        for (index in 0..15) {
            val lambda = XposedHelpers.findClassIfExists(
                "com.android.systemui.battery.view.SamsungBatteryComposeViewKt\$\$ExternalSyntheticLambda$index",
                cl
            ) ?: continue
            fun captured(type: Class<*>) =
                lambda.declaredFields.lastOrNull { it.type == type }?.apply { isAccessible = true }

            val stateField = captured(stateCls) ?: continue
            val textField = captured(String::class.java) ?: continue
            val paintField = captured(Paint::class.java) ?: continue
            hookDraw(lambda, stateField, textField, paintField)
            hooked = true
        }
        return hooked
    }

    private fun hookDraw(lambda: Class<*>, stateField: Field, textField: Field, paintField: Field) {
        // Drawing happens on the UI thread and never nests, so plain fields carry the saved values
        // from "before" to "after".
        var savedText: String? = null
        var savedTextSize = 0f
        var drawSwallowed = false

        XposedBridge.hookAllMethods(lambda, "invoke", object : XC_MethodHook(PRIORITY_HIGHEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                // Subscribes the draw scope, so a change repaints without recomposing.
                signals?.observeDraw()
                signals?.observeLayout()

                val cfg = XposedConfig.get()
                if (!cfg.enabled || !cfg.statusBarEnabled) return
                if (FlexyPixelBatteryBridge.isDirectHookActive()) return
                val self = param.thisObject ?: return
                val state = stateField.get(self) ?: return

                if (FlexyPixelBatteryBridge.isPriorityFallbackActive() &&
                    FlexyPixelBatteryBridge.drawComposeFallback(param.args.firstOrNull(), state, context(), cfg)
                ) {
                    param.result = Unit
                    return
                }

                drawSwallowed = true
                val entry = entries[state] ?: return
                val stockText = textField.get(self) as? String ?: return
                val paint = paintField.get(self) as? Paint ?: return

                val number = currentNumber(cfg)
                val layout = entry.layoutFor(cfg, number)
                fields.write(state, layout)

                savedText = stockText
                savedTextSize = paint.textSize
                val text = if (stockText.endsWith("%")) "$number%" else number
                textField.set(self, text)
                paint.textSize = layout.fontSize
                val width = paint.measureText(text)
                if (width > layout.maxTextWidth) {
                    paint.textSize = layout.fontSize * (layout.maxTextWidth / width) * 0.98f
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                savedText?.let { text ->
                    savedText = null
                    runCatching {
                        textField.set(param.thisObject, text)
                        (paintField.get(param.thisObject) as? Paint)?.textSize = savedTextSize
                    }
                }
                val swallowed = drawSwallowed
                drawSwallowed = false
                if (swallowed && !FlexyPixelBatteryBridge.isFlexyActive() &&
                    FlexyPixelBatteryBridge.confirmFlexyInstalledOrTagged(context(), null)
                ) {
                    FlexyPixelBatteryBridge.markPriorityFallbackActive(onConfigChanged)
                }
            }
        })

        // Runs last. If another module (Flexy) replaces the draw call, this never executes.
        XposedBridge.hookAllMethods(lambda, "invoke", object : XC_MethodHook(PRIORITY_LOWEST) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                drawSwallowed = false
            }
        })
    }
}
