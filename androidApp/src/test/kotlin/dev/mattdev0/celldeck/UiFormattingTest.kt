package dev.mattdev0.celldeck

import dev.mattdev0.celldeck.ui.components.formatBytesHuman
import dev.mattdev0.celldeck.ui.components.formatMbHuman
import dev.mattdev0.celldeck.ui.components.formatMbps
import dev.mattdev0.celldeck.ui.components.formatUptimeSeconds
import org.junit.Assert.assertEquals
import org.junit.Test

class UiFormattingTest {
    @Test
    fun formattingHelpersProduceCleanReadableUnits() {
        assertEquals("0.00", formatMbps(0.0))
        assertEquals("14.5", formatMbps(14.52))
        assertEquals("122", formatMbps(122.4))
        assertEquals("1.93 GB", formatBytesHuman(2_075_625_260L))
        assertEquals("27.2 GB", formatMbHuman(27826.35))
        assertEquals("3h 24m", formatUptimeSeconds(12278L))
    }
}
