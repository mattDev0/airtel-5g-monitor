package com.airtel.monitor.data.dto

/**
 * Speed from cumulative MB counters that only move in coarse steps.
 *
 * The ZLT X20's WAN byte counters (cmd 18 / cmd 133) don't count mobile data. Its cmd 205 `flow_dl` /
 * `flow_ul` do, but they jump about 4 MB at a time every few seconds, so a 2 s delta reads 0 or several
 * times the real rate. Averaging over a window of [windowMs] tracks the real rate (measured within ~6%
 * of a 2 MB/s throttled download on 2026-11-30).
 */
class FlowRateWindow(private val windowMs: Long = 10_000L) {
    private data class Sample(val timeMs: Long, val dlMb: Double, val ulMb: Double)

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun reset() = samples.clear()

    /** Adds a reading and returns (download, upload) in KB/s. */
    @Synchronized
    fun add(nowMs: Long, dlMb: Double, ulMb: Double): Pair<Double, Double> {
        if (!dlMb.isFinite() || !ulMb.isFinite()) return 0.0 to 0.0
        val last = samples.lastOrNull()
        // Counters restart when the data session reconnects; start over rather than report a negative rate.
        if (last != null && (dlMb < last.dlMb || ulMb < last.ulMb || nowMs <= last.timeMs)) samples.clear()
        samples.addLast(Sample(nowMs, dlMb, ulMb))
        while (samples.size > 2 && nowMs - samples[1].timeMs >= windowMs) samples.removeFirst()
        val first = samples.first()
        val dt = (nowMs - first.timeMs) / 1000.0
        if (samples.size < 2 || dt < 1.0) return 0.0 to 0.0
        val dl = ((dlMb - first.dlMb) * 1024.0 / dt).coerceAtLeast(0.0)
        val ul = ((ulMb - first.ulMb) * 1024.0 / dt).coerceAtLeast(0.0)
        return dl to ul
    }
}
