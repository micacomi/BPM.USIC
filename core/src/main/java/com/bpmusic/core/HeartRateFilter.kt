package com.bpmusic.core

/**
 * Wrist PPG is noisy. Two specific problems:
 *  - isolated garbage samples (wrist flexion during lifting, loose strap)
 *  - genuine lag of 5-20s behind real HR during intervals
 *
 * Median-of-N kills the spikes without smearing them across neighbours the way
 * a mean would. The EMA on top gives the controller something continuous to
 * chase. Do NOT make alpha too small: you are already fighting sensor lag.
 */
class HeartRateFilter(
    private val medianWindow: Int = 5,
    private val alpha: Double = 0.18,
) {
    private val window = ArrayDeque<Double>()
    private var ema: Double? = null

    /** Physiologically implausible readings are dropped before they reach the window. */
    fun accept(raw: Double): Boolean = raw in 30.0..230.0

    fun push(raw: Double): Double {
        if (!accept(raw)) return ema ?: raw
        window.addLast(raw)
        while (window.size > medianWindow) window.removeFirst()

        val median = window.sorted()[window.size / 2]
        val prev = ema
        ema = if (prev == null) median else prev + alpha * (median - prev)
        return ema!!
    }

    val value: Double? get() = ema

    fun reset() {
        window.clear()
        ema = null
    }
}
