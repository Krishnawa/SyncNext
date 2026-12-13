package com.homelab.tgsync.core

/** A measurement at a moment; null when it was not available then. */
data class Point(val time: Long, val value: Double?)

data class SeriesSummary(val current: Double?, val min: Double?, val max: Double?, val average: Double?)

/** A series reduced to what a graph can show. */
data class Chart(
    /** Average per time slot, oldest first. Null is a real gap: no data was recorded. */
    val slots: List<Double?>,
    val summary: SeriesSummary
)

object Series {
    /**
     * Spreads [points] (any order) over [count] equal time slots ending at [to]. [current] is only
     * reported if the newest reading is recent, so an old value is never shown as the present one.
     */
    fun chart(points: List<Point>, from: Long, to: Long, count: Int, freshMillis: Long = 60_000): Chart {
        require(to > from && count > 0)
        val sums = DoubleArray(count)
        val counts = IntArray(count)
        val values = mutableListOf<Double>()
        var newest: Point? = null
        for (point in points) {
            if (point.time < from || point.time > to) continue
            if (newest == null || point.time >= newest.time) newest = point
            val value = point.value ?: continue
            val slot = (((point.time - from).toDouble() / (to - from)) * count).toInt().coerceIn(0, count - 1)
            sums[slot] += value
            counts[slot]++
            values += value
        }
        return Chart(
            (0 until count).map { if (counts[it] == 0) null else sums[it] / counts[it] },
            SeriesSummary(
                newest?.takeIf { to - it.time <= freshMillis }?.value,
                values.minOrNull(), values.maxOrNull(), values.takeIf { it.isNotEmpty() }?.average()
            )
        )
    }
}
