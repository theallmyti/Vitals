package com.pcmonitor.app.ui.components

import kotlin.math.roundToInt

/**
 * Words for TalkBack: charts and bars are drawn on a canvas, so without these a screen reader
 * hears nothing (or "unlabelled") where a sighted person sees a trend.
 */
object ChartDescriptions {

    /** "CPU temperature, Dec 18 to Dec 25: highest 91°C, lowest 40°C, latest 52°C." */
    fun series(name: String, values: List<Float>, unit: String, period: String): String {
        val real = values.filter { !it.isNaN() }
        if (real.isEmpty()) return "$name, $period: no data."
        fun f(v: Float) = "${v.roundToInt()}$unit"
        if (real.size == 1) return "$name, $period: ${f(real[0])}."
        return "$name, $period: highest ${f(real.max())}, lowest ${f(real.min())}, latest ${f(real.last())}."
    }

    /** "RAM usage, 49%": progress 0..1. */
    fun bar(label: String, progress: Float): String =
        "$label, ${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
}
