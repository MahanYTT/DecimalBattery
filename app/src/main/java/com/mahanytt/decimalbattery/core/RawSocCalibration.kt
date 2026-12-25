package com.mahanytt.decimalbattery.core

import kotlin.math.abs
import kotlin.math.floor

/**
 * Works out the unit of a generic raw SOC register (0.01%, Q8.8 Maxim RepSOC, 0.1% or 0.001%) by
 * comparing it with the integer percentage Android reports.
 */
object RawSocCalibration {
    data class Reading(val percent: Double, val divisor: Double, val certain: Boolean)

    private val DIVISORS = doubleArrayOf(100.0, 256.0, 10.0, 1000.0)

    /**
     * @param knownDivisor a divisor from an earlier [Reading.certain] result. Below 1% several
     * units fit the same register value, so the one learned higher up has to be reused.
     */
    fun calibrate(raw: Int, osCapacity: Int?, knownDivisor: Double? = null): Reading? {
        if (raw < 0) return null
        if (knownDivisor != null) {
            val pct = raw / knownDivisor
            if (pct <= 100.5) return Reading(pct.coerceAtMost(100.0), knownDivisor, certain = true)
        }
        if (osCapacity != null && osCapacity in 0..100) {
            // Exactly one unit can land inside [os, os + 1) from 1% upwards.
            DIVISORS.firstOrNull { floor(raw / it).toInt() == osCapacity }?.let {
                return Reading((raw / it).coerceAtMost(100.0), it, certain = osCapacity >= 1)
            }
            // The OS value may be rounded or rescaled, so accept a neighbour as a second choice.
            DIVISORS
                .filter { raw / it <= 100.5 && abs(floor(raw / it) - osCapacity) <= 1.0 }
                .minByOrNull { abs(raw / it - (osCapacity + 0.5)) }
                ?.let { return Reading((raw / it).coerceAtMost(100.0), it, certain = false) }
        }
        val divisor = when (raw) {
            in 0..1000 -> 10.0
            in 1001..10_000 -> 100.0
            in 10_001..25_600 -> 256.0
            in 25_601..100_000 -> 1000.0
            else -> return null
        }
        return Reading(raw / divisor, divisor, certain = false)
    }
}
