package com.mahanytt.decimalbattery.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numbers are close to a Galaxy S26 Ultra status bar pill, in pixels. */
class PillGeometryTest {
    private val critical = StockPill(
        displayLevel = 4, showIcon = true, showBackground = true, isRtl = false,
        width = 96, height = 56, iconWidth = 22, fontSize = 44f,
        iconOffsetX = 14, textOffsetX = 58, textBaselineY = 43f
    )

    private fun layout(pill: StockPill, textWidth: Float = 62f, boost: Int = 0) = PillGeometry.decimal(
        pill = pill, fontSize = 42f, textWidth = textWidth, stockTextWidth = 25f,
        digitCenterY = -15f, widthBoostPct = boost
    )

    private val boosts = listOf(-15, 0, 20, 45)

    @Test
    fun `critical level fits the warning icon and the decimals side by side`() {
        for (boost in boosts) for (textWidth in listOf(62f, 88f)) {
            val out = layout(critical, textWidth, boost)
            val textLeft = out.textOffsetX - textWidth / 2f
            val textRight = out.textOffsetX + textWidth / 2f
            assertTrue("icon inside", out.iconOffsetX >= 0)
            assertTrue("no overlap", textLeft >= out.iconOffsetX + critical.iconWidth)
            assertTrue("text inside", textRight <= out.width)
            assertTrue("not shrunk", textWidth <= out.maxTextWidth)
        }
    }

    @Test
    fun `right to left mirrors the icon`() {
        for (boost in boosts) {
            val out = layout(critical.copy(isRtl = true), boost = boost)
            assertTrue(out.textOffsetX + 31f <= out.iconOffsetX)
            assertTrue(out.textOffsetX - 31f >= 0f)
            assertTrue(out.iconOffsetX + critical.iconWidth <= out.width)
        }
    }

    @Test
    fun `number alone is centred and never clipped`() {
        for (boost in boosts) {
            val out = layout(critical.copy(showIcon = false), boost = boost)
            assertEquals(out.width / 2, out.textOffsetX)
            assertTrue(out.width >= 62)
            assertTrue(out.maxTextWidth >= 62f)
        }
    }

    @Test
    fun `without a background the icon moves by what the decimals add`() {
        val plain = critical.copy(showBackground = false, textOffsetX = 4, iconOffsetX = 34)
        val out = layout(plain)
        assertEquals(plain.width + 37, out.width)
        assertEquals(plain.iconOffsetX + 37, out.iconOffsetX)
        assertEquals(plain.textOffsetX, out.textOffsetX)

        val iconFirst = layout(plain.copy(isRtl = true, textOffsetX = 34, iconOffsetX = 4))
        assertEquals(4, iconFirst.iconOffsetX)
        assertEquals(34, iconFirst.textOffsetX)
        assertEquals(plain.width + 37, iconFirst.width)
    }

    @Test
    fun `digits are centred vertically`() {
        assertEquals(56 / 2f + 15f, layout(critical).textBaselineY, 0f)
    }
}
