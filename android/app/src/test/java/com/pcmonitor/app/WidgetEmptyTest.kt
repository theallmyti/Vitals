package com.pcmonitor.app

import com.pcmonitor.app.data.repository.DeviceListState
import com.pcmonitor.app.widget.WidgetEmpty
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The widget's text when it has no computers to show. */
class WidgetEmptyTest {

    @Test
    fun `says loading only while the first list is on its way`() {
        assertEquals("Loading your computers…", WidgetEmpty.long(signedIn = true, state = DeviceListState.LOADING))
        assertEquals("Loading…", WidgetEmpty.short(signedIn = true, state = DeviceListState.LOADING))
    }

    @Test
    fun `an account with no computers gets a clear empty state, not loading`() {
        val long = WidgetEmpty.long(signedIn = true, state = DeviceListState.LOADED)
        val short = WidgetEmpty.short(signedIn = true, state = DeviceListState.LOADED)
        assertTrue(long.startsWith("No computers yet"))
        assertTrue(long.contains("Add device"))
        assertEquals("No computers yet", short)
        assertFalse(long.contains("Loading"))
    }

    @Test
    fun `a failed first load says so instead of loading forever`() {
        assertEquals("Couldn't reach Vitals. It will try again soon.", WidgetEmpty.long(true, DeviceListState.FAILED))
        assertEquals("Can't reach Vitals", WidgetEmpty.short(true, DeviceListState.FAILED))
    }

    @Test
    fun `signed out always asks to sign in, whatever the list state`() {
        for (state in DeviceListState.values()) {
            assertEquals("Open Vitals and sign in to see your computers here.", WidgetEmpty.long(false, state))
            assertEquals("Sign in to Vitals", WidgetEmpty.short(false, state))
        }
    }
}
