package com.mahanytt.decimalbattery.xposed

import kotlin.math.roundToInt

/** The pill as One UI laid it out for the integer percentage. All values are pixels. */
internal data class StockPill(
    val displayLevel: Int,
    /** True for the charging bolt, battery protection, power saving and the critical "!" alike. */
    val showIcon: Boolean,
    val showBackground: Boolean,
    val isRtl: Boolean,
    val width: Int,
    val height: Int,
    val iconWidth: Int,
    val fontSize: Float,
    val iconOffsetX: Int,
    val textOffsetX: Int,
    val textBaselineY: Float
)

internal data class PillLayout(
    val width: Int,
    val fontSize: Float,
    val iconOffsetX: Int,
    val textOffsetX: Int,
    val textBaselineY: Float,
    /** Widest the number may get before it has to shrink. */
    val maxTextWidth: Float
)

/** Pure layout maths for the One UI 8.5 / 9 Compose battery pill. */
internal object PillGeometry {

    fun stock(pill: StockPill) = PillLayout(
        width = pill.width,
        fontSize = pill.fontSize,
        iconOffsetX = pill.iconOffsetX,
        textOffsetX = pill.textOffsetX,
        textBaselineY = pill.textBaselineY,
        maxTextWidth = Float.MAX_VALUE
    )

    /**
     * @param textWidth width of the decimal number at [fontSize]
     * @param stockTextWidth width of One UI's integer at its own font size
     * @param digitCenterY vertical centre of the digits relative to the baseline
     * @param widthBoostPct the user's padding adjustment, -15..45
     */
    fun decimal(
        pill: StockPill,
        fontSize: Float,
        textWidth: Float,
        stockTextWidth: Float,
        digitCenterY: Float,
        widthBoostPct: Int
    ): PillLayout {
        val boost = widthBoostPct / 100f
        val baseline = pill.height / 2f - digitCenterY
        val hasIcon = pill.showIcon && pill.iconWidth > 0
        return when {
            !pill.showBackground -> withoutBackground(pill, fontSize, textWidth, stockTextWidth, baseline, boost)
            hasIcon -> withIcon(pill, fontSize, textWidth, baseline, boost)
            else -> textOnly(pill, fontSize, textWidth, baseline, boost)
        }
    }

    private fun textOnly(
        pill: StockPill, fontSize: Float, textWidth: Float, baseline: Float, boost: Float
    ): PillLayout {
        val sidePad = (pill.height * 0.24f).roundToInt().coerceAtLeast(8)
        val needed = textWidth + sidePad * 2f
        val width = (needed * (1f + boost)).roundToInt().coerceAtLeast((textWidth + 10f).roundToInt())
        return PillLayout(
            width = width,
            fontSize = fontSize,
            iconOffsetX = pill.iconOffsetX,
            textOffsetX = width / 2,
            textBaselineY = baseline,
            maxTextWidth = (width - 8f).coerceAtLeast(16f)
        )
    }

    /** Icon and number share the pill; the text paint is centre aligned. */
    private fun withIcon(
        pill: StockPill, fontSize: Float, textWidth: Float, baseline: Float, boost: Float
    ): PillLayout {
        val h = pill.height.toFloat()
        val leading = pill.iconOffsetX.coerceIn((h * 0.14f).roundToInt(), (h * 0.26f).roundToInt())
        val gap = (h * 0.13f).roundToInt().coerceAtLeast(4)
        val trailing = (h * 0.20f).roundToInt().coerceAtLeast(leading)
        val needed = leading + pill.iconWidth + gap + textWidth + trailing
        val delta = (needed * boost).roundToInt()

        val padIcon = (leading + delta * 0.42f).roundToInt().coerceAtLeast(4)
        val padGap = (gap + delta * 0.16f).roundToInt().coerceAtLeast(3)
        val padText = (trailing + delta * 0.42f).roundToInt().coerceAtLeast(5)
        val minimum = (padIcon + pill.iconWidth + padGap + textWidth + padText).roundToInt()
        val width = (needed + delta).roundToInt().coerceAtLeast(minimum)

        val iconX: Int
        val textStart: Int
        val textEnd: Int
        if (pill.isRtl) {
            iconX = width - padIcon - pill.iconWidth
            textStart = padText
            textEnd = iconX - padGap
        } else {
            iconX = padIcon
            textStart = padIcon + pill.iconWidth + padGap
            textEnd = width - padText
        }
        return PillLayout(
            width = width,
            fontSize = fontSize,
            iconOffsetX = iconX,
            textOffsetX = (textStart + textEnd) / 2,
            textBaselineY = baseline,
            maxTextWidth = (textEnd - textStart + 2f).coerceAtLeast(16f)
        )
    }

    /**
     * Without a background the text paint is left aligned and One UI places the icon on either
     * side of it, so the row grows by exactly what the decimals add and only an icon to the right
     * of the number has to move.
     */
    private fun withoutBackground(
        pill: StockPill, fontSize: Float, textWidth: Float, stockTextWidth: Float, baseline: Float, boost: Float
    ): PillLayout {
        val growth = (textWidth - stockTextWidth).coerceAtLeast(0f)
        val extra = (growth + (textWidth * 0.35f * boost).coerceAtLeast(0f)).roundToInt()
        val iconAfterText = pill.showIcon && pill.iconOffsetX > pill.textOffsetX
        return PillLayout(
            width = pill.width + extra,
            fontSize = fontSize,
            iconOffsetX = if (iconAfterText) pill.iconOffsetX + extra else pill.iconOffsetX,
            textOffsetX = pill.textOffsetX,
            textBaselineY = baseline,
            maxTextWidth = maxOf(textWidth, stockTextWidth) + 2f
        )
    }
}
