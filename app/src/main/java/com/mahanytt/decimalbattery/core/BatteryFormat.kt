package com.mahanytt.decimalbattery.core

import android.text.SpannableStringBuilder
import android.text.Spanned
import kotlin.math.floor

/** Turns a raw percentage into the text shown on every hooked surface. */
object BatteryFormat {
    // Matches "41%", "41 %" and the no-break spaces many locales put before the sign.
    private val INTEGER_PERCENT = Regex("(?<![\\d.,])(\\d{1,3})([\\s\\u00A0\\u202F]?)%(?!\\d)")

    /**
     * Formats without the '%' sign (`41.2`, `41.25`, `41,2`, `0.2`).
     *
     * Truncates instead of rounding, like the kernel does, so 18.96% shows as 18.9 rather than
     * jumping to 19.0 while the OS still reports 18%.
     */
    fun number(
        percent: Double,
        decimalPlaces: Int,
        keepHundredClean: Boolean = false,
        useCommaDecimal: Boolean = false
    ): String {
        val clamped = percent.coerceIn(0.0, 100.0)
        if (keepHundredClean && clamped >= 99.99) return "100"
        val separator = if (useCommaDecimal) ',' else '.'
        return if (decimalPlaces <= 1) {
            val tenths = floor(clamped * 10.0 + 1e-6).toInt()
            "${tenths / 10}$separator${tenths % 10}"
        } else {
            val hundredths = floor(clamped * 100.0 + 1e-6).toInt()
            val fraction = hundredths % 100
            "${hundredths / 100}$separator${fraction / 10}${fraction % 10}"
        }
    }

    /**
     * Text of the same length made of the widest digit. Sizing the pill from this instead of the
     * live number keeps its width still while the digits tick.
     */
    fun widthTemplate(number: String): String {
        if (number.startsWith("100")) return number
        return buildString(number.length) {
            for (c in number) append(if (c.isDigit()) '8' else c)
        }
    }

    /**
     * Replaces the integer percentage [intLevel] inside a larger UI string, keeping existing
     * spans. Returns [original] unchanged when it isn't there.
     */
    fun replaceIntegerPercent(
        original: CharSequence,
        intLevel: Int,
        decimalPercentWithSign: String
    ): CharSequence {
        val match = INTEGER_PERCENT.findAll(original)
            .firstOrNull { it.groupValues[1].toInt() == intLevel }
            ?: return original
        val replacement = decimalPercentWithSign.dropLast(1) + match.groupValues[2] + "%"
        return if (original is Spanned) {
            SpannableStringBuilder(original).replace(match.range.first, match.range.last + 1, replacement)
        } else {
            original.replaceRange(match.range, replacement)
        }
    }
}

fun DecimalBatterySettings.number(percent: Double): String =
    BatteryFormat.number(percent, decimalPlaces, keepHundredClean, useCommaDecimal)

fun DecimalBatterySettings.percent(percent: Double): String = number(percent) + "%"
