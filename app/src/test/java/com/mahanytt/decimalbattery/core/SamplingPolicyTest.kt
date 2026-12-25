package com.mahanytt.decimalbattery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SamplingPolicyTest {
    @Test
    fun `stays fast while the number moves`() {
        for (ticks in 0..3) assertEquals(250L, SamplingPolicy.nextDelayMs(250L, ticks))
    }

    @Test
    fun `slows down to three seconds while it does not`() {
        assertEquals(500L, SamplingPolicy.nextDelayMs(250L, 4))
        assertEquals(1_000L, SamplingPolicy.nextDelayMs(250L, 5))
        assertEquals(3_000L, SamplingPolicy.nextDelayMs(250L, 7))
        assertEquals(3_000L, SamplingPolicy.nextDelayMs(2_000L, Int.MAX_VALUE))
    }

    @Test
    fun `never polls faster than configured`() {
        for (base in longArrayOf(200, 250, 500, 1_000, 2_000, 10_000)) for (ticks in 0..50) {
            assertTrue(SamplingPolicy.nextDelayMs(base, ticks) >= base)
        }
    }
}
