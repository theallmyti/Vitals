package com.pcmonitor.app

import com.pcmonitor.app.data.model.AlertSeverity
import com.pcmonitor.app.ui.components.alertIconArgb
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** WCAG 1.4.11: icons need 3:1 against what is behind them. */
class AlertIconContrastTest {

    private val card = 0xFFFDF6E3 // WhiteCardBg, the alert card

    private fun channel(argb: Long, shift: Int) = ((argb shr shift) and 0xFF).toDouble() / 255.0

    private fun luminance(argb: Long): Double {
        fun lin(c: Double) = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(channel(argb, 16)) + 0.7152 * lin(channel(argb, 8)) + 0.0722 * lin(channel(argb, 0))
    }

    private fun contrast(a: Long, b: Long): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    /** The icon's circle: its own colour at 15% over the card. */
    private fun tint(fg: Long, bg: Long, alpha: Double): Long {
        fun mix(shift: Int) = Math.round(channel(fg, shift) * 255 * alpha + channel(bg, shift) * 255 * (1 - alpha))
        return (0xFFL shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    @Test
    fun `every alert icon is at least 3 to 1 on its tinted circle`() {
        for (s in AlertSeverity.values()) {
            val icon = alertIconArgb(s)
            val ratio = contrast(icon, tint(icon, card, 0.15))
            assertTrue("$s icon is only ${"%.2f".format(ratio)}:1", ratio >= 3.0)
        }
    }

    @Test
    fun `the old bright orange really failed`() {
        assertTrue(contrast(0xFFFFB74D, card) < 3.0)
    }
}
