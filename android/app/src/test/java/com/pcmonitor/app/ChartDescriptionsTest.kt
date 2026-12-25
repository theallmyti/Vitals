package com.pcmonitor.app

import com.pcmonitor.app.ui.components.ChartDescriptions
import org.junit.Assert.assertEquals
import org.junit.Test

/** What TalkBack says for charts and bars (they are canvas drawings with no text of their own). */
class ChartDescriptionsTest {

    @Test
    fun `a chart says its highest, lowest and latest value`() {
        assertEquals(
            "CPU temperature, Dec 18 to Dec 25: highest 91°C, lowest 40°C, latest 52°C.",
            ChartDescriptions.series("CPU temperature", listOf(40f, 91.2f, 60f, 52f), "°C", "Dec 18 to Dec 25")
        )
    }

    @Test
    fun `one point or none still makes a sentence`() {
        assertEquals("CPU, recent readings: 47°C.", ChartDescriptions.series("CPU", listOf(47f), "°C", "recent readings"))
        assertEquals("CPU, recent readings: no data.", ChartDescriptions.series("CPU", emptyList(), "°C", "recent readings"))
        assertEquals("CPU, recent readings: no data.", ChartDescriptions.series("CPU", listOf(Float.NaN), "°C", "recent readings"))
    }

    @Test
    fun `a bar says its label and percentage, clamped`() {
        assertEquals("RAM Usage, 49%", ChartDescriptions.bar("RAM Usage", 0.49f))
        assertEquals("Disk, 100%", ChartDescriptions.bar("Disk", 1.7f))
        assertEquals("Disk, 0%", ChartDescriptions.bar("Disk", -1f))
    }
}
