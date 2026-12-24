package com.pcmonitor.app.data.export

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Log export (History screen): one computer's per-minute readings and its alerts, written as
 * CSV, Excel (.xlsx) or JSON. Plain Kotlin with no Android or org.json types, so it is unit tested
 * on the JVM. Numbers always use a dot (Locale.US), whatever the phone's language.
 */
enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    CSV("CSV", "csv", "text/csv"),
    XLSX("Excel", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    JSON("JSON", "json", "application/json"),
}

data class ExportReading(
    val minuteTs: Long,
    val cpuUtilAvg: Double,
    val cpuUtilMax: Double,
    val ramPctAvg: Double,
    val ramPctMax: Double,
    val cpuTempAvg: Double? = null,
    val cpuTempMax: Double? = null,
    val gpuTempMax: Double? = null,
    val gpuUtilAvg: Double? = null,
    val batteryPct: Double? = null,
    /** Drive name -> % free at the end of the minute. */
    val diskFreePct: Map<String, Double> = emptyMap(),
)

data class ExportAlert(
    val createdAt: Long,
    val type: String,
    val value: Double? = null,
    val threshold: Double? = null,
    val drive: String? = null,
)

data class ExportData(
    val deviceId: String,
    val deviceName: String,
    val fromMs: Long,
    val toMs: Long,
    val readings: List<ExportReading>,
    val alerts: List<ExportAlert>,
) {
    /** Every drive seen anywhere in the range, in first-seen order: one column each. */
    val drives: List<String> = readings.flatMap { it.diskFreePct.keys }.distinct()
}

object LogExport {

    fun fileName(data: ExportData, format: ExportFormat, zone: TimeZone = TimeZone.getDefault()): String {
        val safe = data.deviceName.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifBlank { "computer" }
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(data.toMs))
        return "vitals-$safe-$day.${format.extension}"
    }

    fun write(data: ExportData, format: ExportFormat, out: OutputStream, zone: TimeZone = TimeZone.getDefault()) {
        when (format) {
            ExportFormat.CSV -> out.write(csv(data, zone).toByteArray(Charsets.UTF_8))
            ExportFormat.JSON -> out.write(json(data, zone).toByteArray(Charsets.UTF_8))
            ExportFormat.XLSX -> xlsx(data, out, zone)
        }
    }

    // --- shared ------------------------------------------------------------------------------

    private fun localTime(ms: Long, zone: TimeZone): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }.format(Date(ms))

    private fun isoTime(ms: Long, zone: TimeZone): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = zone }.format(Date(ms))

    private fun num(v: Double?): String = when {
        v == null || v.isNaN() || v.isInfinite() -> ""
        v == Math.rint(v) && kotlin.math.abs(v) < 1e15 -> v.toLong().toString()
        else -> String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }

    private val readingHeaders = listOf(
        "CPU use avg %", "CPU use max %", "RAM use avg %", "RAM use max %",
        "CPU temp avg °C", "CPU temp max °C", "GPU temp max °C", "GPU use avg %", "Battery %",
    )

    private fun readingValues(r: ExportReading): List<Double?> = listOf(
        r.cpuUtilAvg, r.cpuUtilMax, r.ramPctAvg, r.ramPctMax,
        r.cpuTempAvg, r.cpuTempMax, r.gpuTempMax, r.gpuUtilAvg, r.batteryPct,
    )

    /** What an alert means in plain words (same wording as the app's Alerts list). */
    fun alertText(a: ExportAlert): String = when (a.type) {
        "cpuTemp" -> "CPU temperature ${num(a.value)}°C, above the ${num(a.threshold)}°C limit"
        "gpuTemp" -> "GPU temperature ${num(a.value)}°C, above the ${num(a.threshold)}°C limit"
        "ram" -> "Memory use above ${num(a.threshold)}%"
        "disk" -> "Drive ${a.drive ?: "?"} below ${num(a.threshold)}% free (${num(a.value)}% left)"
        "offline" -> "Offline: no data for ${num(a.value)} minutes"
        else -> a.type
    }

    // --- CSV: one time-sorted table, a row per reading or alert --------------------------------

    private fun csvCell(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun csv(data: ExportData, zone: TimeZone = TimeZone.getDefault()): String {
        val header = listOf("Time", "Unix ms", "Row") + readingHeaders +
            data.drives.map { "Free % $it" } + listOf("Alert value", "Alert limit", "Alert drive", "Alert")
        val rows = mutableListOf<Pair<Long, List<String>>>()
        for (r in data.readings) {
            rows += r.minuteTs to (
                listOf(localTime(r.minuteTs, zone), r.minuteTs.toString(), "reading") +
                    readingValues(r).map(::num) +
                    data.drives.map { num(r.diskFreePct[it]) } +
                    listOf("", "", "", "")
                )
        }
        for (a in data.alerts) {
            rows += a.createdAt to (
                listOf(localTime(a.createdAt, zone), a.createdAt.toString(), "alert:${a.type}") +
                    List(readingHeaders.size + data.drives.size) { "" } +
                    listOf(num(a.value), num(a.threshold), a.drive ?: "", alertText(a))
                )
        }
        val sb = StringBuilder("\uFEFF") // BOM: Excel then reads °C and drive names as UTF-8
        sb.append(header.joinToString(",") { csvCell(it) }).append("\r\n")
        rows.sortedBy { it.first }.forEach { (_, cells) -> sb.append(cells.joinToString(",") { csvCell(it) }).append("\r\n") }
        return sb.toString()
    }

    // --- JSON -----------------------------------------------------------------------------------

    private fun jsonStr(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append(String.format(Locale.US, "\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun jsonNum(v: Double?): String = num(v).ifEmpty { "null" }

    fun json(data: ExportData, zone: TimeZone = TimeZone.getDefault()): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"device\": {\"id\": ${jsonStr(data.deviceId)}, \"name\": ${jsonStr(data.deviceName)}},\n")
        sb.append("  \"from\": ${jsonStr(isoTime(data.fromMs, zone))},\n")
        sb.append("  \"to\": ${jsonStr(isoTime(data.toMs, zone))},\n")
        sb.append("  \"units\": {\"temperature\": \"°C\", \"use\": \"%\", \"diskFree\": \"% free\"},\n")
        sb.append("  \"readings\": [")
        data.readings.forEachIndexed { i, r ->
            sb.append(if (i == 0) "\n" else ",\n")
            sb.append("    {\"time\": ${jsonStr(isoTime(r.minuteTs, zone))}, \"minuteTs\": ${r.minuteTs}")
            sb.append(", \"cpuUtilAvg\": ${jsonNum(r.cpuUtilAvg)}, \"cpuUtilMax\": ${jsonNum(r.cpuUtilMax)}")
            sb.append(", \"ramPctAvg\": ${jsonNum(r.ramPctAvg)}, \"ramPctMax\": ${jsonNum(r.ramPctMax)}")
            sb.append(", \"cpuTempAvg\": ${jsonNum(r.cpuTempAvg)}, \"cpuTempMax\": ${jsonNum(r.cpuTempMax)}")
            sb.append(", \"gpuTempMax\": ${jsonNum(r.gpuTempMax)}, \"gpuUtilAvg\": ${jsonNum(r.gpuUtilAvg)}")
            sb.append(", \"batteryPct\": ${jsonNum(r.batteryPct)}, \"diskFreePct\": {")
            sb.append(r.diskFreePct.entries.joinToString(", ") { "${jsonStr(it.key)}: ${jsonNum(it.value)}" })
            sb.append("}}")
        }
        sb.append(if (data.readings.isEmpty()) "],\n" else "\n  ],\n")
        sb.append("  \"alerts\": [")
        data.alerts.forEachIndexed { i, a ->
            sb.append(if (i == 0) "\n" else ",\n")
            sb.append("    {\"time\": ${jsonStr(isoTime(a.createdAt, zone))}, \"createdAt\": ${a.createdAt}")
            sb.append(", \"type\": ${jsonStr(a.type)}, \"value\": ${jsonNum(a.value)}, \"limit\": ${jsonNum(a.threshold)}")
            sb.append(", \"drive\": ${a.drive?.let(::jsonStr) ?: "null"}, \"text\": ${jsonStr(alertText(a))}}")
        }
        sb.append(if (data.alerts.isEmpty()) "]\n" else "\n  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    // --- Excel (.xlsx): a minimal Office Open XML package, sheets "Readings" and "Alerts" ------

    private fun xml(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < ' ' -> {} // not allowed in XML 1.0
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun col(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) { val m = (n - 1) % 26; sb.insert(0, ('A' + m)); n = (n - 1) / 26 }
        return sb.toString()
    }

    /** Excel's date number (days since 1899-12-30) for this moment in the phone's time zone. */
    private fun excelDate(ms: Long, zone: TimeZone): Double = (ms + zone.getOffset(ms)) / 86_400_000.0 + 25569.0

    private sealed interface Cell
    private data class Txt(val s: String) : Cell
    private data class Num(val v: Double?) : Cell
    private data class When(val ms: Long) : Cell

    private fun sheetXml(rows: List<List<Cell>>, zone: TimeZone): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        sb.append("""<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
        sb.append("""<cols><col min="1" max="1" width="19" customWidth="1"/></cols><sheetData>""")
        rows.forEachIndexed { r, cells ->
            sb.append("<row r=\"${r + 1}\">")
            cells.forEachIndexed { c, cell ->
                val ref = "${col(c)}${r + 1}"
                when (cell) {
                    is Txt -> if (cell.s.isNotEmpty()) sb.append("<c r=\"$ref\" t=\"inlineStr\"${if (r == 0) " s=\"2\"" else ""}><is><t>${xml(cell.s)}</t></is></c>")
                    is Num -> num(cell.v).takeIf { it.isNotEmpty() }?.let { sb.append("<c r=\"$ref\"><v>$it</v></c>") }
                    is When -> sb.append("<c r=\"$ref\" s=\"1\"><v>${String.format(Locale.US, "%.8f", excelDate(cell.ms, zone))}</v></c>")
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    fun xlsx(data: ExportData, out: OutputStream, zone: TimeZone = TimeZone.getDefault()) {
        val readings = mutableListOf<List<Cell>>()
        readings += (listOf("Time") + readingHeaders + data.drives.map { "Free % $it" }).map(::Txt)
        for (r in data.readings) {
            readings += listOf<Cell>(When(r.minuteTs)) + readingValues(r).map(::Num) + data.drives.map { Num(r.diskFreePct[it]) }
        }
        val alerts = mutableListOf<List<Cell>>()
        alerts += listOf("Time", "Type", "Value", "Limit", "Drive", "Alert").map(::Txt)
        for (a in data.alerts.sortedBy { it.createdAt }) {
            alerts += listOf(When(a.createdAt), Txt(a.type), Num(a.value), Num(a.threshold), Txt(a.drive ?: ""), Txt(alertText(a)))
        }

        val files = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Readings" sheetId="1" r:id="rId1"/><sheet name="Alerts" sheetId="2" r:id="rId2"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
            // Style 1: date-time cells; style 2: bold header.
            "xl/styles.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="yyyy-mm-dd hh:mm"/></numFmts><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs></styleSheet>""",
            "xl/worksheets/sheet1.xml" to sheetXml(readings, zone),
            "xl/worksheets/sheet2.xml" to sheetXml(alerts, zone),
        )
        val zip = ZipOutputStream(out)
        for ((name, content) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        zip.finish()
    }
}
