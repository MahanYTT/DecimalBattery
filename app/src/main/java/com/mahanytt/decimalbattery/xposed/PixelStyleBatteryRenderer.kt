package com.mahanytt.decimalbattery.xposed

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.mahanytt.decimalbattery.core.BatterySnapshot
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import kotlin.math.roundToInt

/**
 * Vector battery renderer compatible with Flexy's Pixel / iOS 27 Status Icons geometry,
 * extended to render hardware fuel-gauge decimal percentages (`91.4`, `91.40`, `91,40`)
 * with dynamic capsule sizing, fractional fill bar, and DST_OUT knockout typography.
 *
 * Uses the same 13.0-unit virtual height coordinate system (`0.132f .. 12.868f`) as
 * `dev.flexy.pixelstatusicons.PixelBattery` so status-bar alignment, scaling, and cap nub
 * proportions match seamlessly.
 */
object PixelStyleBatteryRenderer {
    const val VIRTUAL_HEIGHT = 13.0f
    private const val BASE_BODY_WIDTH = 24.0f
    private const val CAP_GAP = 0.8226f
    private const val CAP_WIDTH = 1.66f
    private const val CAP_HEIGHT = 4.05f
    private const val CAP_TOTAL_EXTRA = CAP_GAP + CAP_WIDTH // 2.4826f
    private const val BOLT_WIDTH = 5.0f
    private const val BOLT_HEIGHT = 8.4f
    private const val BASE_FONT_SIZE_UNITS = 12.2f

    private const val COLOR_CHARGING = 0xFF18CC47.toInt()
    private const val COLOR_POWER_SAVE = 0xFFFFC917.toInt()
    private const val COLOR_LOW = 0xFFFF0E01.toInt()

    private val dstOutXfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)

    private val capPath: Path by lazy {
        // M0,0 H0.35 C0.52,0 1.66,0.68 1.66,1.22 V2.84 C1.66,3.37 0.52,4.05 0.35,4.05 H0 Z
        Path().apply {
            moveTo(0f, 0f)
            lineTo(0.35f, 0f)
            cubicTo(0.52f, 0f, 1.66f, 0.68f, 1.66f, 1.22f)
            lineTo(1.66f, 2.84f)
            cubicTo(1.66f, 3.37f, 0.52f, 4.05f, 0.35f, 4.05f)
            lineTo(0f, 4.05f)
            close()
        }
    }

    private val boltPath: Path by lazy {
        // Matches dev.flexy.pixelstatusicons.BoltFix bolt coordinates
        Path().apply {
            moveTo(3.9f, 0.3f)
            lineTo(0.3f, 5.0f)
            lineTo(2.5f, 5.0f)
            lineTo(1.9f, 8.7f)
            lineTo(5.3f, 3.8f)
            lineTo(3.1f, 3.8f)
            close()
        }
    }

    private val plusPath: Path by lazy {
        // Compact '+' badge for Power Save / Battery Saver attribution in text-only mode
        Path().apply {
            addRect(2.1f, 0.5f, 3.3f, 5.5f, Path.Direction.CW)
            addRect(0.2f, 2.4f, 5.2f, 3.6f, Path.Direction.CW)
        }
    }

    private val shapePaintTl = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    }

    private val cutoutPaintTl = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            xfermode = dstOutXfermode
        }
    }

    private val boltCutoutPaintTl = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 0.55f
            strokeJoin = Paint.Join.ROUND
            xfermode = dstOutXfermode
        }
    }

    private val boltFillPaintTl = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 0.55f
            strokeJoin = Paint.Join.ROUND
        }
    }

    @Volatile
    private var cachedBundledTypeface: Typeface? = null
    @Volatile
    private var attemptedBundledLoad = false

    private val systemRoundedBoldTypeface: Typeface by lazy {
        runCatching {
            val fwa = Resources.getSystem().configuration.fontWeightAdjustment
            val adj = if (fwa == Int.MAX_VALUE) 0 else fwa
            val weight = (700 + adj).coerceIn(1, 1000)
            Typeface.create(Typeface.DEFAULT, weight, false)
        }.getOrElse {
            Typeface.DEFAULT_BOLD
        }
    }

    private fun resolveDigitTypeface(context: Context?, overrideTypeface: Typeface?): Typeface {
        if (overrideTypeface != null) return overrideTypeface
        if (!attemptedBundledLoad && context != null) {
            attemptedBundledLoad = true
            for (assetPath in arrayOf(
                "pixelstatusicons/SFProRounded-Mid.otf",
                "pixelstatusicons/SFProRounded-Bold.otf"
            )) {
                val loaded = runCatching {
                    Typeface.createFromAsset(context.assets, assetPath)
                }.getOrNull()
                if (loaded != null) {
                    cachedBundledTypeface = loaded
                    break
                }
            }
        }
        return cachedBundledTypeface ?: systemRoundedBoldTypeface
    }

    private fun createDigitMeasurePaint(typeface: Typeface): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            runCatching {
                fontVariationSettings = "'wght' 700, 'ROND' 100"
            }
        }
    }

    private fun buildSquircleBodyPath(bodyW: Float): Path {
        val w = bodyW.coerceAtLeast(14.0f)
        return Path().apply {
            moveTo(-0.004f, 6.5f)
            lineTo(0f, 4.982f)
            cubicTo(0f, 1.844f, 1.712f, 0.132f, 4.85f, 0.132f)
            lineTo(w - 4.85f, 0.132f)
            cubicTo(w - 1.712f, 0.132f, w, 1.844f, w, 4.982f)
            lineTo(w, 8.018f)
            cubicTo(w, 11.156f, w - 1.712f, 12.868f, w - 4.85f, 12.868f)
            lineTo(4.85f, 12.868f)
            cubicTo(1.712f, 12.868f, 0f, 11.156f, 0f, 8.018f)
            close()
        }
    }

    private fun templateFor(snap: BatterySnapshot, cfg: DecimalBatterySettings): String {
        val dot = if (cfg.useCommaDecimal) "," else "."
        val intLvl = snap.intCapacity.coerceIn(0, 100)
        return when {
            intLvl >= 100 && cfg.keepHundredClean -> "100"
            intLvl >= 100 -> if (cfg.decimalPlaces >= 2) "100${dot}00" else "100${dot}0"
            intLvl < 10 -> if (cfg.decimalPlaces >= 2) "8${dot}88" else "8${dot}8"
            else -> if (cfg.decimalPlaces >= 2) "88${dot}88" else "88${dot}8"
        }
    }

    private fun formatDecimal(snap: BatterySnapshot, cfg: DecimalBatterySettings): String {
        return FuelGaugeReader.formatNumber(
            percent = snap.percent,
            decimalPlaces = cfg.decimalPlaces,
            keepHundredClean = cfg.keepHundredClean,
            useCommaDecimal = cfg.useCommaDecimal
        )
    }

    private fun alphaColor(color: Int, fraction: Float): Int {
        val a = (255f * fraction).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    /**
     * Computes the virtual capsule body width (in 13.0f-height units, excluding the cap nub).
     */
    fun computeBodyWidthUnits(
        snap: BatterySnapshot,
        cfg: DecimalBatterySettings,
        charging: Boolean,
        context: Context? = null,
        typefaceOverride: Typeface? = null
    ): Float {
        val tf = resolveDigitTypeface(context, typefaceOverride)
        val p = createDigitMeasurePaint(tf).apply {
            textSize = BASE_FONT_SIZE_UNITS * (cfg.pillTextScalePct / 100f)
        }
        val template = templateFor(snap, cfg)
        val textW = p.measureText(template)
        val showBolt = charging && snap.intCapacity < 100
        val boltSpace = if (showBolt) BOLT_WIDTH + 1.1f else 0f
        val sidePad = if (showBolt) 2.5f else 2.9f
        val minSafe = sidePad * 2f + textW + boltSpace
        val boost = cfg.pillWidthBoostPct / 100f
        val boosted = (minSafe * (1f + boost)).coerceAtLeast(minSafe - 0.6f)
        return boosted.coerceAtLeast(BASE_BODY_WIDTH)
    }

    /**
     * Returns total Pixel/iOS battery width including body + cap gap + cap nub (in 13.0f units).
     */
    fun computeBodyAndCapWidthUnits(
        snap: BatterySnapshot,
        cfg: DecimalBatterySettings,
        charging: Boolean,
        context: Context? = null,
        typefaceOverride: Typeface? = null
    ): Float {
        return computeBodyWidthUnits(snap, cfg, charging, context, typefaceOverride) + CAP_TOTAL_EXTRA
    }

    /**
     * Returns total width in 13.0f-height virtual units for hide-background / text-only mode.
     */
    fun computeTextOnlyWidthUnits(
        snap: BatterySnapshot,
        cfg: DecimalBatterySettings,
        hasAttribution: Boolean,
        context: Context? = null,
        typefaceOverride: Typeface? = null
    ): Float {
        val tf = resolveDigitTypeface(context, typefaceOverride)
        val size = 13.78f * (cfg.pillTextScalePct / 100f)
        val p = createDigitMeasurePaint(tf).apply {
            textSize = size
        }
        val template = templateFor(snap, cfg)
        val numW = p.measureText(template)
        val attrW = if (hasAttribution) {
            5.6f
        } else {
            p.textSize = size * 0.62f
            p.measureText("%")
        }
        val base = numW + attrW + 2.2f
        val boost = cfg.pillWidthBoostPct / 100f
        return (base * (1f + boost)).coerceAtLeast(numW + attrW + 1.2f)
    }

    /**
     * Computes pixel width for a given pixel height using the 13.0f virtual height scale.
     */
    fun computeWidthPx(
        heightPx: Int,
        snap: BatterySnapshot,
        cfg: DecimalBatterySettings,
        hideBackground: Boolean,
        charging: Boolean,
        powerSave: Boolean,
        showPercent: Boolean,
        context: Context? = null,
        typefaceOverride: Typeface? = null
    ): Int {
        if (heightPx <= 0) return 0
        val units = when {
            hideBackground -> computeTextOnlyWidthUnits(
                snap = snap,
                cfg = cfg,
                hasAttribution = charging || powerSave,
                context = context,
                typefaceOverride = typefaceOverride
            )
            showPercent -> computeBodyAndCapWidthUnits(
                snap = snap,
                cfg = cfg,
                charging = charging,
                context = context,
                typefaceOverride = typefaceOverride
            )
            else -> BASE_BODY_WIDTH + CAP_TOTAL_EXTRA
        }
        return (units * heightPx / VIRTUAL_HEIGHT).roundToInt().coerceAtLeast(1)
    }

    /**
     * Renders the Pixel / iOS 27 style battery with hardware decimal text cleanly into [bounds].
     */
    fun draw(
        canvas: Canvas,
        bounds: Rect,
        snap: BatterySnapshot,
        cfg: DecimalBatterySettings,
        charging: Boolean,
        powerSave: Boolean,
        tint: Int,
        darkTheme: Boolean,
        showPercent: Boolean,
        hideBackground: Boolean,
        context: Context? = null,
        typefaceOverride: Typeface? = null
    ) {
        if (bounds.isEmpty) return

        val tf = resolveDigitTypeface(context, typefaceOverride)
        val percent = snap.percent.coerceIn(0.0, 100.0)
        val intLevel = snap.intCapacity.coerceIn(0, 100)
        val full = intLevel >= 100

        val fillColor = when {
            powerSave -> COLOR_POWER_SAVE
            charging -> COLOR_CHARGING
            intLevel <= 20 -> COLOR_LOW
            else -> tint
        }
        val bgAlpha = if (darkTheme) 0.45f else 0.30f
        val backgroundColor = alphaColor(tint, bgAlpha)
        val text = formatDecimal(snap, cfg)

        if (hideBackground) {
            val textOnlyColor = if (charging || powerSave) tint else fillColor
            drawTextOnly(
                canvas = canvas,
                bounds = bounds,
                text = text,
                charging = charging,
                powerSave = powerSave,
                color = textOnlyColor,
                cfg = cfg,
                typeface = tf
            )
            return
        }

        val showBolt = charging && !full && showPercent
        val desiredUnits = if (showPercent) {
            computeBodyAndCapWidthUnits(snap, cfg, charging, context, tf)
        } else {
            BASE_BODY_WIDTH + CAP_TOTAL_EXTRA
        }

        val scaleY = bounds.height() / VIRTUAL_HEIGHT
        val availUnitsW = if (scaleY > 0f) bounds.width() / scaleY else desiredUnits
        // Fit into drawn bounds without clipping the right terminal cap if parent container has not widened yet
        val totalUnits = minOf(desiredUnits, availUnitsW).coerceAtLeast(18.0f)
        val bodyW = (totalUnits - CAP_TOTAL_EXTRA).coerceAtLeast(14.0f)

        val bodyPath = buildSquircleBodyPath(bodyW)

        val layer = canvas.saveLayer(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat(),
            null
        )

        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(scaleY, scaleY)

        val shapePaint = shapePaintTl.get()!!
        val boltFillPaint = boltFillPaintTl.get()!!

        // 1. Unfilled capsule background (or solid fill when 100%)
        shapePaint.xfermode = null
        shapePaint.color = if (full) fillColor else backgroundColor
        canvas.drawPath(bodyPath, shapePaint)

        // 2. Smooth fractional level fill clipped inside bodyW
        if (percent > 0.0 && !full) {
            canvas.save()
            val fillRight = ((percent / 100.0).coerceIn(0.0, 1.0).toFloat() * bodyW)
            canvas.clipRect(0f, 0f, fillRight, VIRTUAL_HEIGHT)
            shapePaint.color = fillColor
            canvas.drawPath(bodyPath, shapePaint)
            canvas.restore()
        }

        // 3. Percentage digits (+ inline bolt when charging < 100%)
        if (showPercent) {
            val glyphColor = when {
                powerSave -> Color.BLACK
                charging -> Color.WHITE
                intLevel <= 20 -> Color.WHITE
                else -> 0 // DST_OUT cutout
            }
            drawInsidePillTextAndBolt(
                canvas = canvas,
                bodyW = bodyW,
                text = text,
                drawBolt = showBolt,
                glyphColor = glyphColor,
                cfg = cfg,
                typeface = tf
            )
        } else if (charging) {
            // Centered bolt in icon-only mode when charging
            canvas.save()
            canvas.translate((bodyW - BOLT_WIDTH) / 2f, (VIRTUAL_HEIGHT - BOLT_HEIGHT) / 2f)
            boltFillPaint.color = Color.WHITE
            canvas.drawPath(boltPath, boltFillPaint)
            canvas.restore()
        }

        // 4. Terminal cap nub (neutral outline color matching Patch 0005)
        canvas.save()
        canvas.translate(bodyW + CAP_GAP, (VIRTUAL_HEIGHT - CAP_HEIGHT) / 2f + 0.0037f)
        shapePaint.xfermode = null
        shapePaint.color = if (full && !charging && !powerSave) fillColor else backgroundColor
        canvas.drawPath(capPath, shapePaint)
        canvas.restore()

        canvas.restoreToCount(layer)
    }

    private fun drawInsidePillTextAndBolt(
        canvas: Canvas,
        bodyW: Float,
        text: String,
        drawBolt: Boolean,
        glyphColor: Int,
        cfg: DecimalBatterySettings,
        typeface: Typeface
    ) {
        val refSize = 100f
        val pathPaint = createDigitMeasurePaint(typeface).apply {
            textSize = refSize
        }
        val rawPath = Path()
        pathPaint.getTextPath(text, 0, text.length, 0f, 0f, rawPath)
        val rawBounds = RectF()
        rawPath.computeBounds(rawBounds, true)
        if (rawBounds.width() <= 0f || rawBounds.height() <= 0f) return

        val boltReserve = if (drawBolt) BOLT_WIDTH + 0.8f else 0f
        val sideMargin = if (drawBolt) 2.2f else 2.6f
        val maxTextW = (bodyW - sideMargin * 2f - boltReserve).coerceAtLeast(8f)
        val maxTextH = 9.8f

        var scale = (BASE_FONT_SIZE_UNITS * (cfg.pillTextScalePct / 100f)) / refSize
        if (rawBounds.width() * scale > maxTextW) {
            scale = (maxTextW / rawBounds.width()) * 0.98f
        }
        if (rawBounds.height() * scale > maxTextH) {
            scale = minOf(scale, maxTextH / rawBounds.height())
        }

        val drawnTextW = rawBounds.width() * scale
        val drawnTextH = rawBounds.height() * scale
        val gapBetweenTextAndBolt = if (drawBolt) 0.9f else 0f
        val totalContentW = drawnTextW + gapBetweenTextAndBolt + if (drawBolt) BOLT_WIDTH else 0f

        val contentStartX = ((bodyW - totalContentW) / 2f).coerceAtLeast(sideMargin * 0.7f)
        val originY = (VIRTUAL_HEIGHT - drawnTextH) / 2f

        val m = Matrix().apply {
            setTranslate(-rawBounds.left, -rawBounds.top)
            postScale(scale, scale)
            postTranslate(contentStartX, originY)
        }
        rawPath.transform(m)

        val textPaintToUse = if (glyphColor == 0) {
            cutoutPaintTl.get()!!
        } else {
            shapePaintTl.get()!!.apply {
                xfermode = null
                color = glyphColor
            }
        }
        canvas.drawPath(rawPath, textPaintToUse)

        if (drawBolt) {
            val boltScale = (drawnTextH / BOLT_HEIGHT).coerceIn(0.82f, 1.0f)
            val scaledBoltH = BOLT_HEIGHT * boltScale
            val boltX = contentStartX + drawnTextW + gapBetweenTextAndBolt - 0.3f * boltScale
            val boltY = (VIRTUAL_HEIGHT - scaledBoltH) / 2f - 0.3f * boltScale

            canvas.save()
            canvas.translate(boltX, boltY)
            canvas.scale(boltScale, boltScale)
            if (glyphColor == 0) {
                canvas.drawPath(boltPath, boltCutoutPaintTl.get()!!)
            } else {
                val bf = boltFillPaintTl.get()!!
                bf.color = glyphColor
                canvas.drawPath(boltPath, bf)
            }
            canvas.restore()
        }
    }

    private fun drawTextOnly(
        canvas: Canvas,
        bounds: Rect,
        text: String,
        charging: Boolean,
        powerSave: Boolean,
        color: Int,
        cfg: DecimalBatterySettings,
        typeface: Typeface
    ) {
        val density = Resources.getSystem().displayMetrics.density
        val baseH = minOf(bounds.height().toFloat(), density * 12.4f)
        var textSize = baseH * 1.06f * (cfg.pillTextScalePct / 100f)

        val paint = createDigitMeasurePaint(typeface).apply {
            this.color = color
            this.textSize = textSize
        }

        val scaleFactor = baseH / VIRTUAL_HEIGHT
        val hasGlyph = charging || powerSave
        val attrW = if (hasGlyph) (5.4f * scaleFactor) else 0f
        val gap = 0.03f * baseH

        val numW = paint.measureText(text)
        var pctW = 0f
        if (!hasGlyph) {
            paint.textSize = textSize * 0.62f
            pctW = paint.measureText("%")
            paint.textSize = textSize
        }

        val totalW = numW + gap + attrW + pctW
        val availW = bounds.width().toFloat().coerceAtLeast(16f)
        if (totalW > availW && totalW > 0f) {
            val shrink = (availW / totalW) * 0.96f
            textSize *= shrink
            paint.textSize = textSize
        }

        val rect = Rect()
        paint.getTextBounds("0", 0, 1, rect)
        val zeroCenterY = (rect.top + rect.bottom) / 2f
        val baselineY = bounds.exactCenterY() - zeroCenterY + 0.025f * baseH

        paint.getTextBounds(text, 0, text.length, rect)
        val startX = bounds.left.toFloat() - rect.left.toFloat()
        canvas.drawText(text, startX, baselineY, paint)

        val afterNumX = startX + paint.measureText(text) + gap
        if (!hasGlyph) {
            paint.textSize = textSize * 0.62f
            paint.getTextBounds("%", 0, 1, rect)
            val pctBaselineY = bounds.exactCenterY() - ((rect.top + rect.bottom) / 2f) + 0.025f * baseH
            canvas.drawText("%", afterNumX, pctBaselineY, paint)
        } else {
            val glyph = if (charging) boltPath else plusPath
            val glyphH = if (charging) BOLT_HEIGHT else 6.0f
            val glyphScale = (baseH / VIRTUAL_HEIGHT) * (textSize / (baseH * 1.06f))
            val glyphY = bounds.exactCenterY() - (glyphH * glyphScale) / 2f
            canvas.save()
            canvas.translate(afterNumX, glyphY)
            canvas.scale(glyphScale, glyphScale)
            val shapePaint = shapePaintTl.get()!!
            shapePaint.xfermode = null
            shapePaint.color = color
            canvas.drawPath(glyph, shapePaint)
            canvas.restore()
        }
    }
}
