package com.pcmonitor.app.data.export

import com.pcmonitor.app.data.remote.ConvexHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Downloads what a log export holds: per-minute readings from `dashboard:history`, one day per
 * call (a 7-day read in one call is ~10k rows, near Convex's per-call limits), and the account's
 * alerts for the device from `dashboard:alertHistory`. Throws IOException with a message for the
 * user when Vitals can't be reached.
 */
class LogExportRepository(private val tokenProvider: () -> String?) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(
        deviceId: String,
        deviceName: String,
        days: Int = 7,
        now: Long = System.currentTimeMillis(),
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): ExportData = withContext(Dispatchers.IO) {
        val token = tokenProvider()?.takeIf { it.isNotBlank() } ?: throw IOException("You're signed out. Sign in again and retry.")
        val from = now - days * DAY_MS
        val readings = mutableListOf<ExportReading>()
        for (d in 0 until days) {
            onProgress(d, days + 1)
            val since = from + d * DAY_MS
            val until = if (d == days - 1) now + 60_000 else since + DAY_MS
            val arr = call(
                "dashboard:history",
                JSONObject().put("token", token).put("deviceId", deviceId).put("sinceMs", since).put("untilMs", until),
            ) as? JSONArray ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { readings += reading(it) }
        }
        onProgress(days, days + 1)
        val alertsArr = call(
            "dashboard:alertHistory",
            JSONObject().put("token", token).put("deviceId", deviceId).put("sinceMs", from),
        ) as? JSONArray ?: JSONArray()
        val alerts = (0 until alertsArr.length()).mapNotNull { alertsArr.optJSONObject(it)?.let(::alert) }
        onProgress(days + 1, days + 1)
        ExportData(deviceId, deviceName, from, now, readings.sortedBy { it.minuteTs }, alerts.sortedBy { it.createdAt })
    }

    private fun call(path: String, args: JSONObject): Any? {
        val req = ConvexHttp.request("query", path, args)
        val body = try {
            http.newCall(req).execute().use { it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw IOException("Couldn't reach Vitals. Check your connection and try again.", e)
        }
        val env = try { JSONObject(body) } catch (e: Exception) { throw IOException("Vitals sent an unexpected answer. Try again.") }
        if (env.optString("status") != "success") {
            throw IOException(env.optString("errorMessage").substringAfterLast("ConvexError: ").lineSequence().firstOrNull()?.ifBlank { null } ?: "Export failed. Try again.")
        }
        return env.opt("value")
    }

    private fun JSONObject.dbl(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null

    private fun reading(o: JSONObject): ExportReading {
        val disks = linkedMapOf<String, Double>()
        o.optJSONArray("disks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                disks[d.optString("name")] = d.optDouble("freePct", 0.0)
            }
        }
        return ExportReading(
            minuteTs = o.optLong("minuteTs"),
            cpuUtilAvg = o.optDouble("cpuUtilAvg", 0.0),
            cpuUtilMax = o.optDouble("cpuUtilMax", 0.0),
            ramPctAvg = o.optDouble("ramPctAvg", 0.0),
            ramPctMax = o.optDouble("ramPctMax", 0.0),
            cpuTempAvg = o.dbl("cpuTempAvg"),
            cpuTempMax = o.dbl("cpuTempMax"),
            gpuTempMax = o.dbl("gpuTempMax"),
            gpuUtilAvg = o.dbl("gpuUtilAvg"),
            batteryPct = o.dbl("batteryPct"),
            diskFreePct = disks,
        )
    }

    private fun alert(o: JSONObject) = ExportAlert(
        createdAt = o.optLong("createdAt"),
        type = o.optString("type"),
        value = o.dbl("value"),
        threshold = o.dbl("threshold"),
        drive = o.optString("drive").ifBlank { null },
    )

    companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
