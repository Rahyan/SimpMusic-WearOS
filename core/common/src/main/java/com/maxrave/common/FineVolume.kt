package com.maxrave.common

import kotlin.math.*

fun nextVolumePercent(current: Int, detents: Int, step: Int): Int {
    require(step in listOf(1, 2, 5))
    if (detents == 0) return current.coerceIn(0, 100)
    val base = if (detents > 0) floor(current.coerceIn(0, 100).toDouble() / step).toInt()
        else ceil(current.coerceIn(0, 100).toDouble() / step).toInt()
    return ((base.toLong() + detents.toLong()) * step).coerceIn(0, 100).toInt()
}

data class FineVolumeTarget(val systemIndex: Int, val gain: Float)

/** Use the next native step with attenuation, never amplification. Native dB values preserve its curve. */
fun fineVolumeTarget(percent: Int, maximum: Int, lowerDb: Float? = null, upperDb: Float? = null): FineVolumeTarget {
    require(maximum > 0)
    val exact = percent.coerceIn(0, 100) * maximum.toDouble() / 100
    val upper = ceil(exact).toInt().coerceIn(0, maximum)
    if (upper == 0) return FineVolumeTarget(0, 1f)
    val fraction = exact - floor(exact)
    if (fraction == 0.0) return FineVolumeTarget(upper, 1f)
    val gain = if (lowerDb?.isFinite() == true && upperDb?.isFinite() == true && upperDb >= lowerDb)
        10.0.pow(((lowerDb + (upperDb - lowerDb) * fraction) - upperDb) / 20).toFloat()
    else (exact / upper).toFloat()
    return FineVolumeTarget(upper, gain.coerceIn(0f, 1f))
}
