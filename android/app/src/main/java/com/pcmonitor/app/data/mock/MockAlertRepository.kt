package com.pcmonitor.app.data.mock

import android.util.Log
import com.pcmonitor.app.data.model.Alert
import com.pcmonitor.app.data.model.AlertCategory
import com.pcmonitor.app.data.model.AlertSeverity
import com.pcmonitor.app.data.remote.ConvexHttp
import com.pcmonitor.app.data.repository.AlertRepository
import com.pcmonitor.app.data.repository.DeviceRepository
import com.pcmonitor.app.data.repository.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MockAlertRepository(
    private val deviceRepository: DeviceRepository,
    private val userPreferencesRepository: UserPreferencesRepository? = null
) : AlertRepository {

    companion object {
        private const val TAG = "AlertRepository"
    }

    private var activeUserEmail: String = ""
    // The server has no per-alert delete: alerts dismissed on this phone are hidden locally so the
    // 15 s sync does not bring them back. Read state is kept across syncs the same way.
    private val dismissedIds: MutableSet<String> = java.util.Collections.synchronizedSet(
        (userPreferencesRepository?.dismissedAlertIds() ?: emptySet()).toMutableSet()
    )
    private val readIds = mutableSetOf<String>()

    // Zero fake alerts: starts completely empty
    private val _alerts = MutableStateFlow<List<Alert>>(emptyList())
    override val alerts: StateFlow<List<Alert>> = _alerts.asStateFlow()
    private val _loadState = MutableStateFlow(com.pcmonitor.app.data.repository.LoadState.LOADING)
    override val loadState: StateFlow<com.pcmonitor.app.data.repository.LoadState> = _loadState.asStateFlow()

    private val repositoryScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val httpClient = OkHttpClient.Builder()
        .dns(ConvexHttp.fallbackDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    init {
        relabelOnDeviceChanges()
        // Observe user session changes
        userPreferencesRepository?.let { prefs ->
            repositoryScope.launch {
                combine(prefs.isLoggedIn, prefs.userEmail) { loggedIn, email ->
                    Pair(loggedIn, email)
                }.collect { (loggedIn, email) ->
                    if (!loggedIn || email.isBlank()) {
                        activeUserEmail = ""
                        readIds.clear()
                        _alerts.value = emptyList()
                        _loadState.value = com.pcmonitor.app.data.repository.LoadState.LOADING
                    } else {
                        if (activeUserEmail != email) _loadState.value = com.pcmonitor.app.data.repository.LoadState.LOADING
                        activeUserEmail = email
                        syncAlertsWithConvex()
                    }
                }
            }
        }

        // Periodically poll Convex Cloud for genuine alerts
        repositoryScope.launch {
            while (isActive) {
                delay(15000L) // Poll every 15 seconds
                syncAlertsWithConvex()
            }
        }
    }

    private suspend fun syncAlertsWithConvex() {
        val token = userPreferencesRepository?.getSessionToken()
        if (token.isNullOrBlank()) return
        var answered = false
        try {
            val req = ConvexHttp.request("query", "devices:getMyAlerts", JSONObject().put("token", token))
            val resp = withContext(Dispatchers.IO) { httpClient.newCall(req).execute() }
            if (resp.isSuccessful) {
                val body = resp.body?.string()
                if (!body.isNullOrBlank()) {
                    val env = JSONObject(body)
                    val arr = env.optJSONArray("value")
                    if (arr != null) {
                        val fetched = parseConvexAlerts(arr)
                            .filter { it.id !in dismissedIds }
                            .map { if (it.id in readIds) it.copy(isRead = true) else it }
                        if (fetched != _alerts.value) {
                            _alerts.value = fetched
                        }
                        answered = true
                    }
                }
            }
            resp.close()
        } catch (e: Exception) {
            Log.d(TAG, "Error fetching alerts: ${e.message}")
        }
        // A monitoring app must not show an empty list as "all normal" when it couldn't ask.
        _loadState.value = if (answered) com.pcmonitor.app.data.repository.LoadState.LOADED else com.pcmonitor.app.data.repository.LoadState.FAILED
    }

    /**
     * The server sends only the device id. Alerts can arrive before the device list does, so
     * an unknown id is "Removed device" only once the list has loaded; until then the name is
     * blank and [relabelOnDeviceChanges] fills it in.
     */
    private fun nameFor(deviceId: String): String {
        val devices = deviceRepository.devices.value
        return devices.find { it.id == deviceId }?.name ?: if (devices.isEmpty()) "" else "Removed device"
    }

    private fun relabelOnDeviceChanges() {
        repositoryScope.launch {
            deviceRepository.devices.collect { devices ->
                if (devices.isEmpty()) return@collect
                val current = _alerts.value
                val relabeled = current.map { a ->
                    val name = devices.find { it.id == a.deviceId }?.name ?: "Removed device"
                    if (a.deviceName != name) a.copy(deviceName = name) else a
                }
                if (relabeled != current) _alerts.value = relabeled
            }
        }
    }

    private fun parseConvexAlerts(arr: JSONArray): List<Alert> {
        val list = mutableListOf<Alert>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("_id")
            val type = obj.optString("type")
            val value = obj.optDouble("value", 0.0).toFloat()
            val threshold = obj.optDouble("threshold", 0.0).toFloat()
            val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            val deviceId = obj.optString("deviceId")
            // The server sends only the device id: name it from the user's device list.
            val devName = obj.optString("deviceName").ifBlank { nameFor(deviceId) }
            // Shared with this account: the limits are the owner's, not "yours".
            val whose = if (deviceRepository.devices.value.find { it.id == deviceId }?.shared == true) "the" else "your"

            val (severity, category, title, description) = when (type) {
                "cpuTemp" -> Quadruple(
                    AlertSeverity.CRITICAL,
                    AlertCategory.CPU_TEMP,
                    "CPU Temperature Critical",
                    "CPU temperature is ${Math.round(value)}°C, above $whose ${Math.round(threshold)}°C limit."
                )
                "gpuTemp" -> Quadruple(
                    AlertSeverity.WARNING,
                    AlertCategory.GPU_TEMP,
                    "GPU Temperature High",
                    "GPU temperature is ${Math.round(value)}°C, above $whose ${Math.round(threshold)}°C limit."
                )
                "ram" -> Quadruple(
                    AlertSeverity.WARNING,
                    AlertCategory.RAM_USAGE,
                    "RAM Usage High",
                    "Memory utilization is above ${Math.round(threshold)}%."
                )
                "disk" -> Quadruple(
                    AlertSeverity.WARNING,
                    AlertCategory.DISK_SPACE,
                    "Disk Space Low",
                    "Drive ${obj.optString("drive").ifBlank { "?" }} has less than ${Math.round(threshold)}% free space (${Math.round(value)}% left)."
                )
                "offline" -> Quadruple(
                    AlertSeverity.OFFLINE,
                    AlertCategory.DEVICE_OFFLINE,
                    "Device Offline",
                    "No data for ${maxOf(3, Math.round(value))} minutes. It may be turned off, asleep or disconnected."
                )
                else -> Quadruple(
                    AlertSeverity.INFO,
                    AlertCategory.DEVICE_ONLINE,
                    "System Notification",
                    "Telemetry event triggered."
                )
            }

            list.add(
                Alert(
                    id = id,
                    deviceId = deviceId,
                    deviceName = devName,
                    title = title,
                    description = description,
                    severity = severity,
                    category = category,
                    timestamp = createdAt,
                    isRead = false,
                    value = value,
                    threshold = threshold
                )
            )
        }
        return list
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    override suspend fun addAlert(alert: Alert) {
        _alerts.value = listOf(alert) + _alerts.value
    }

    override suspend fun markAsRead(alertId: String) {
        readIds += alertId
        _alerts.value = _alerts.value.map { alert ->
            if (alert.id == alertId) alert.copy(isRead = true) else alert
        }
    }

    override suspend fun clearAlert(alertId: String) {
        dismissedIds += alertId
        userPreferencesRepository?.addDismissedAlertId(alertId)
        _alerts.value = _alerts.value.filter { it.id != alertId }
    }

    override suspend fun clearAllAlerts() {
        _alerts.value = emptyList()
        val token = userPreferencesRepository?.getSessionToken() ?: return
        repositoryScope.launch {
            try {
                val req = ConvexHttp.request("mutation", "devices:clearAlerts", JSONObject().put("token", token))
                withContext(Dispatchers.IO) { httpClient.newCall(req).execute().close() }
            } catch (e: Exception) {
                Log.d(TAG, "Error clearing cloud alerts: ${e.message}")
            }
        }
    }

    override fun getAlertsByDevice(deviceId: String): List<Alert> {
        return _alerts.value.filter { it.deviceId == deviceId }
    }

    override fun getAlertsBySeverity(severity: AlertSeverity): List<Alert> {
        return _alerts.value.filter { it.severity == severity }
    }

    override fun getUnreadCount(): Int {
        return _alerts.value.count { !it.isRead }
    }

    override suspend fun checkThresholds(deviceId: String) {
        // Real-time threshold evaluation is handled by backend mutation agent:pushLatest
    }
}
