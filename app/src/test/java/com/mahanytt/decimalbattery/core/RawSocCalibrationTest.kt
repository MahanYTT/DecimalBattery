package com.mahanytt.decimalbattery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor
import kotlin.math.roundToInt

class RawSocCalibrationTest {
    private val divisors = doubleArrayOf(100.0, 256.0, 10.0, 1000.0)

    @Test
    fun `recognises every unit from one percent upwards`() {
        for (divisor in divisors) for (tenth in 10..999) {
            val percent = tenth / 10.0
            val raw = (percent * divisor).roundToInt()
            val real = raw / divisor
            val reading = RawSocCalibration.calibrate(raw, floor(real).toInt())!!
            assertEquals("raw $raw", divisor, reading.divisor, 0.0)
            assertEquals(real, reading.percent, 1e-9)
            assertTrue(reading.certain)
        }
    }

    @Test
    fun `reuses the learned unit below one percent`() {
        for (divisor in divisors) for (hundredth in 1..99) {
            val raw = (hundredth / 100.0 * divisor).roundToInt()
            val reading = RawSocCalibration.calibrate(raw, 0, knownDivisor = divisor)!!
            assertEquals(raw / divisor, reading.percent, 1e-9)
        }
    }

    @Test
    fun `tolerates an OS value that is one percent off`() {
        assertEquals(49.99, RawSocCalibration.calibrate(4999, 50)!!.percent, 1e-9)
        assertEquals(50.01, RawSocCalibration.calibrate(5001, 49)!!.percent, 1e-9)
    }

    @Test
    fun `falls back to the magnitude without an OS value`() {
        assertEquals(42.5, RawSocCalibration.calibrate(425, null)!!.percent, 1e-9)
        assertEquals(42.5, RawSocCalibration.calibrate(4250, null)!!.percent, 1e-9)
        assertNull(RawSocCalibration.calibrate(-1, 40))
        assertNull(RawSocCalibration.calibrate(500_000, null))
    }
}
