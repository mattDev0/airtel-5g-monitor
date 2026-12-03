package dev.mattdev0.celldeck.domain

import dev.mattdev0.celldeck.model.RouterModel

data class SpeedSample(
    val downMbps: Double,
    val upMbps: Double,
)

/**
 * Computes live Mbps from WAN byte counters (`cmd 18`) on X17U/X17M, or from a 10-second sliding
 * `FlowRateWindow` over `cmd 205` `flow_dl`/`flow_ul` (MB) on X20 where `cmd 18` skips mobile traffic.
 */
class SpeedEstimator(
    private val windowMs: Long = 10_000L,
) {
    private var prevRxBytes: Long? = null
    private var prevTxBytes: Long? = null
    private var prevByteTimestampMs: Long? = null

    private data class FlowPoint(
        val timestampMs: Long,
        val dlMb: Double,
        val ulMb: Double,
    )

    private val flowWindow = ArrayDeque<FlowPoint>()

    fun reset() {
        prevRxBytes = null
        prevTxBytes = null
        prevByteTimestampMs = null
        flowWindow.clear()
    }

    fun update(
        model: RouterModel,
        timestampMs: Long,
        rxBytes: Long?,
        txBytes: Long?,
        flowDlMb: Double?,
        flowUlMb: Double?,
    ): SpeedSample {
        if (model.usesFlowWindowSpeed) {
            return updateFlowWindow(timestampMs, flowDlMb, flowUlMb)
        }
        return updateByteDelta(timestampMs, rxBytes, txBytes)
    }

    private fun updateByteDelta(timestampMs: Long, rxBytes: Long?, txBytes: Long?): SpeedSample {
        if (rxBytes == null || txBytes == null) return SpeedSample(0.0, 0.0)
        val lastRx = prevRxBytes
        val lastTx = prevTxBytes
        val lastTs = prevByteTimestampMs

        prevRxBytes = rxBytes
        prevTxBytes = txBytes
        prevByteTimestampMs = timestampMs

        if (lastRx == null || lastTx == null || lastTs == null) {
            return SpeedSample(0.0, 0.0)
        }
        val elapsedMs = timestampMs - lastTs
        if (elapsedMs <= 0L) return SpeedSample(0.0, 0.0)

        val dRx = (rxBytes - lastRx).coerceAtLeast(0L)
        val dTx = (txBytes - lastTx).coerceAtLeast(0L)
        val elapsedSec = elapsedMs / 1000.0
        val downMbps = (dRx * 8.0) / (elapsedSec * 1_000_000.0)
        val upMbps = (dTx * 8.0) / (elapsedSec * 1_000_000.0)
        return SpeedSample(downMbps, upMbps)
    }

    private fun updateFlowWindow(timestampMs: Long, flowDlMb: Double?, flowUlMb: Double?): SpeedSample {
        if (flowDlMb == null || flowUlMb == null) return SpeedSample(0.0, 0.0)
        flowWindow.addLast(FlowPoint(timestampMs, flowDlMb, flowUlMb))
        while (flowWindow.size > 2 && timestampMs - flowWindow.first().timestampMs > windowMs) {
            flowWindow.removeFirst()
        }
        if (flowWindow.size < 2) return SpeedSample(0.0, 0.0)
        val oldest = flowWindow.first()
        val newest = flowWindow.last()
        val elapsedSec = (newest.timestampMs - oldest.timestampMs) / 1000.0
        if (elapsedSec <= 0.5) return SpeedSample(0.0, 0.0)

        val dDlMb = (newest.dlMb - oldest.dlMb).coerceAtLeast(0.0)
        val dUlMb = (newest.ulMb - oldest.ulMb).coerceAtLeast(0.0)
        // ZLT `flow_dl`/`flow_ul` are reported in MB (1024*1024 bytes or 10^6 bytes -> * 8 Mbit).
        val downMbps = (dDlMb * 8.0) / elapsedSec
        val upMbps = (dUlMb * 8.0) / elapsedSec
        return SpeedSample(downMbps, upMbps)
    }
}
