package com.mahanytt.decimalbattery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale
import kotlin.math.floor

class BatteryFormatTest {
    @Test
    fun `keeps decimals all the way down to zero`() {
        val expected = mapOf(
            5.01 to "5.0", 4.99 to "4.9", 4.3 to "4.3", 1.0 to "1.0", 0.99 to "0.9",
            0.2 to "0.2", 0.05 to "0.0", 0.0 to "0.0"
        )
        for ((percent, text) in expected) assertEquals(text, BatteryFormat.number(percent, 1))
        assertEquals("0.20", BatteryFormat.number(0.2, 2))
        assertEquals("0.05", BatteryFormat.number(0.05, 2))
        assertEquals("4,3", BatteryFormat.number(4.3, 1, useCommaDecimal = true))
    }

    @Test
    fun `truncates and handles full charge`() {
        assertEquals("18.9", BatteryFormat.number(18.96, 1))
        assertEquals("18.96", BatteryFormat.number(18.96, 2))
        assertEquals("100.0", BatteryFormat.number(100.0, 1))
        assertEquals("100.00", BatteryFormat.number(130.0, 2))
        assertEquals("100", BatteryFormat.number(99.995, 2, keepHundredClean = true))
        assertEquals("99.9", BatteryFormat.number(99.95, 1, keepHundredClean = true))
        assertEquals("0.0", BatteryFormat.number(-3.0, 1))
    }

    @Test
    fun `matches String format for every raw step`() {
        for (raw in 0..9780) {
            val percent = raw * 10.0 / 978
            val tenths = String.format(Locale.US, "%.1f", floor(percent * 10.0 + 1e-6) / 10.0)
            val hundredths = String.format(Locale.US, "%.2f", floor(percent * 100.0 + 1e-6) / 100.0)
            assertEquals(tenths, BatteryFormat.number(percent, 1))
            assertEquals(hundredths, BatteryFormat.number(percent, 2))
        }
    }

    @Test
    fun `width template only depends on the length`() {
        assertEquals("8.8", BatteryFormat.widthTemplate("0.2"))
        assertEquals("88,88", BatteryFormat.widthTemplate("41,17"))
        assertEquals("100.0", BatteryFormat.widthTemplate("100.0"))
    }

    @Test
    fun `replaces only the battery level`() {
        fun replace(text: String, level: Int, decimal: String) =
            BatteryFormat.replaceIntegerPercent(text, level, decimal).toString()
        assertEquals("Charging \u00B7 4.3%", replace("Charging \u00B7 4%", 4, "4.3%"))
        assertEquals("4,3 %", replace("4 %", 4, "4,3%"))
        assertEquals("4,3\u00A0%", replace("4\u00A0%", 4, "4,3%"))
        assertEquals("4,3\u202F%", replace("4\u202F%", 4, "4,3%"))
        assertEquals("80% limit, now 4.3%", replace("80% limit, now 4%", 4, "4.3%"))
        for (untouched in listOf("44%", "1.4%", "4", "no level here")) {
            assertSame(untouched, BatteryFormat.replaceIntegerPercent(untouched, 4, "4.3%"))
        }
    }
}
