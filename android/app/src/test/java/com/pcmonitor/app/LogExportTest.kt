package com.pcmonitor.app

import com.pcmonitor.app.data.export.ExportAlert
import com.pcmonitor.app.data.export.ExportData
import com.pcmonitor.app.data.export.ExportFormat
import com.pcmonitor.app.data.export.ExportReading
import com.pcmonitor.app.data.export.LogExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class LogExportTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val t0 = 1_766_620_800_000L // 2025-12-25 00:00 UTC

    private val data = ExportData(
        deviceId = "jd7abc",
        deviceName = "Gaming PC \"main\"",
        fromMs = t0 - 7 * 86_400_000L,
        toMs = t0 + 180_000,
        readings = listOf(
            ExportReading(t0, 12.5, 40.0, 50.0, 55.0, cpuTempAvg = 61.0, diskFreePct = mapOf("C:\\" to 40.0)),
            ExportReading(t0 + 120_000, 8.0, 20.0, 51.25, 52.0, diskFreePct = mapOf("C:\\" to 40.0, "D:\\" to 12.0)),
        ),
        alerts = listOf(
            ExportAlert(t0 + 60_000, "offline", value = 4.0),
            ExportAlert(t0 + 150_000, "disk", value = 9.0, threshold = 10.0, drive = "D:\\"),
        ),
    )

    @Test
    fun csvIsOneTimeSortedTableWithDriveColumnsAndBom() {
        val csv = LogExport.csv(data, utc)
        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.removePrefix("\uFEFF").trimEnd().split("\r\n")
        assertEquals(5, lines.size) // header + 2 readings + 2 alerts
        val header = lines[0].split(",")
        assertEquals("Time", header[0])
        assertTrue(header.contains("Free % C:\\") && header.contains("Free % D:\\"))
        val rows = lines.drop(1).map { it.split(",")[2] }
        assertEquals(listOf("reading", "alert:offline", "reading", "alert:disk"), rows)
        assertTrue(lines[1].startsWith("2025-12-25 00:00:00,$t0,reading,12.5,40,50,55,61,"))
        // A drive the first minute didn't report is an empty cell, not 0.
        val dCol = header.indexOf("Free % D:\\")
        assertEquals("", lines[1].split(",")[dCol])
        assertEquals("12", lines[3].split(",")[dCol])
        assertTrue(lines[2].endsWith("Offline: no data for 4 minutes"))
    }

    @Test
    fun numbersUseADotInEveryLanguage() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertTrue(LogExport.csv(data, utc).contains(",51.25,"))
            assertTrue(LogExport.json(data, utc).contains("\"ramPctAvg\": 51.25"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun jsonEscapesNamesAndUsesNullForMissing() {
        val json = LogExport.json(data, utc)
        assertTrue(json.contains("\"name\": \"Gaming PC \\\"main\\\"\""))
        assertTrue(json.contains("\"cpuTempAvg\": null"))
        assertTrue(json.contains("\"diskFreePct\": {\"C:\\\\\": 40, \"D:\\\\\": 12}"))
        assertTrue(json.contains("\"type\": \"disk\", \"value\": 9, \"limit\": 10, \"drive\": \"D:\\\\\""))
        val empty = LogExport.json(data.copy(readings = emptyList(), alerts = emptyList()), utc)
        assertTrue(empty.contains("\"readings\": [],") && empty.contains("\"alerts\": []"))
    }

    @Test
    fun xlsxHasTwoValidSheetsWithDateCells() {
        val out = ByteArrayOutputStream()
        LogExport.write(data, ExportFormat.XLSX, out, utc)
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) { val e = zip.nextEntry ?: break; entries[e.name] = zip.readBytes() }
        }
        assertTrue(entries.keys.containsAll(listOf("[Content_Types].xml", "xl/workbook.xml", "xl/styles.xml", "xl/worksheets/sheet1.xml", "xl/worksheets/sheet2.xml")))
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        entries.forEach { (_, bytes) -> parser.parse(ByteArrayInputStream(bytes)) } // all well-formed XML
        val sheet1 = parser.parse(ByteArrayInputStream(entries.getValue("xl/worksheets/sheet1.xml")))
        assertEquals(3, sheet1.getElementsByTagName("row").length) // header + 2 readings
        val firstDate = sheet1.getElementsByTagName("c").let { cells ->
            (0 until cells.length).map { cells.item(it) }.first { it.attributes.getNamedItem("r").nodeValue == "A2" }
        }
        assertEquals("1", firstDate.attributes.getNamedItem("s").nodeValue)
        assertEquals(46016.0, firstDate.textContent.toDouble(), 1e-6) // 2025-12-25 in Excel's numbering
        val sheet2 = parser.parse(ByteArrayInputStream(entries.getValue("xl/worksheets/sheet2.xml")))
        assertEquals(3, sheet2.getElementsByTagName("row").length) // header + 2 alerts
    }

    @Test
    fun fileNameIsSafe() {
        assertEquals("vitals-Gaming-PC-main-2025-12-25.xlsx", LogExport.fileName(data, ExportFormat.XLSX, utc))
    }
}
