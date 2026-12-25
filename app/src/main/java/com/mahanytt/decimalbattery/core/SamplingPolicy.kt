package com.mahanytt.decimalbattery.core

/**
 * How long to wait before reading the fuel gauge again.
 *
 * A phone on battery takes tens of seconds to lose 0.1%, so polling at the full rate mostly
 * re-reads the same value. The delay doubles while the displayed number stays put and drops back
 * to the configured rate as soon as it moves.
 */
object SamplingPolicy {
    const val MAX_IDLE_DELAY_MS = 3_000L
    private const val STEADY_TICKS = 3

    fun nextDelayMs(baseMs: Long, unchangedTicks: Int): Long {
        val ceiling = maxOf(baseMs, MAX_IDLE_DELAY_MS)
        val doublings = (unchangedTicks - STEADY_TICKS).coerceIn(0, 10)
        return (baseMs shl doublings).coerceAtMost(ceiling)
    }
}
