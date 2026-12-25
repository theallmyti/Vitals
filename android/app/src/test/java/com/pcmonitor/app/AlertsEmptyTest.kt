package com.pcmonitor.app

import com.pcmonitor.app.data.repository.LoadState
import com.pcmonitor.app.ui.screens.alerts.AlertFilter
import com.pcmonitor.app.ui.screens.alerts.alertsEmptyText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** An empty alert list must not read as an all-clear unless the list really loaded. */
class AlertsEmptyTest {

    private fun allText(state: LoadState, filter: AlertFilter): String =
        alertsEmptyText(state, filter).let { (a, b) -> "$a $b" }.lowercase()

    @Test
    fun `before the first answer it says loading, not normal`() {
        for (filter in AlertFilter.values()) {
            assertEquals("Loading alerts…", alertsEmptyText(LoadState.LOADING, filter).first)
            assertFalse(allText(LoadState.LOADING, filter).contains("normal"))
            assertFalse(allText(LoadState.LOADING, filter).contains("no alerts"))
        }
    }

    @Test
    fun `offline or a failed request says it could not load`() {
        for (filter in AlertFilter.values()) {
            assertEquals("Couldn't load alerts", alertsEmptyText(LoadState.FAILED, filter).first)
            assertFalse(allText(LoadState.FAILED, filter).contains("no alerts"))
        }
    }

    @Test
    fun `a loaded empty list says there are no alerts`() {
        assertEquals("No alerts", alertsEmptyText(LoadState.LOADED, AlertFilter.ALL).first)
        assertEquals("No alerts in this category", alertsEmptyText(LoadState.LOADED, AlertFilter.CRITICAL).first)
    }
}
