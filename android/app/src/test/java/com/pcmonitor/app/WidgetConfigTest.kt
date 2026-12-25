package com.pcmonitor.app

import com.pcmonitor.app.widget.DevicesWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The widget's refresh button and size limits (resource files; unit tests run in the app module). */
class WidgetConfigTest {

    @Test
    fun `the widget has a labelled refresh button`() {
        val layout = File("src/main/res/layout/widget_devices.xml").readText()
        assertTrue(layout.contains("android:id=\"@+id/widget_refresh\""))
        assertTrue(layout.contains("android:contentDescription=\"Refresh\""))
        val code = File("src/main/java/com/pcmonitor/app/widget/DevicesWidget.kt").readText()
        assertTrue(code.contains("setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context))"))
        assertEquals("com.pcmonitor.app.widget.REFRESH", DevicesWidget.ACTION_REFRESH)
    }

    @Test
    fun `the widget can't grow past what it can fill`() {
        // Up to 3 device cards: taller than this is empty space.
        val info = File("src/main/res/xml/widget_devices_info.xml").readText()
        assertTrue(info.contains("android:maxResizeHeight=\"360dp\""))
        assertTrue(info.contains("android:maxResizeWidth=\"520dp\""))
    }
}
