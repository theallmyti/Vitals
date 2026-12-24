package com.pcmonitor.app.ui.screens.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pcmonitor.app.data.model.Device
import com.pcmonitor.app.data.model.HistorySummary
import com.pcmonitor.app.data.repository.DeviceRepository
import com.pcmonitor.app.data.repository.HistoryRepository
import com.pcmonitor.app.data.repository.UserPreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.pcmonitor.app.data.export.ExportFormat
import com.pcmonitor.app.data.export.LogExport
import com.pcmonitor.app.data.export.LogExportRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class HistoryUiState(
    val devices: List<Device> = emptyList(),
    val selectedDeviceId: String = "",
    val summary: HistorySummary? = null,
    val selectedDays: Int = 7,
    val useFahrenheit: Boolean = false,
    val isLoading: Boolean = false
)

class HistoryViewModel(
    initialDeviceId: String,
    private val historyRepository: HistoryRepository,
    private val deviceRepository: DeviceRepository,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    var selectedDeviceId by mutableStateOf(initialDeviceId)
        private set
    var selectedDays by mutableIntStateOf(7)
        private set

    private val _summary = MutableStateFlow<HistorySummary?>(null)

    val uiState: StateFlow<HistoryUiState> = combine(
        deviceRepository.devices,
        _summary,
        preferencesRepository.useFahrenheit
    ) { devices, summary, fahrenheit ->
        HistoryUiState(
            devices = devices,
            selectedDeviceId = selectedDeviceId,
            summary = summary,
            selectedDays = selectedDays,
            useFahrenheit = fahrenheit,
            isLoading = summary == null
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = HistoryUiState(isLoading = true)
    )

    init {
        loadHistory()
    }

    fun onDeviceSelected(deviceId: String) {
        selectedDeviceId = deviceId
        loadHistory()
    }

    fun onDaysSelected(days: Int) {
        selectedDays = days
        loadHistory()
    }

    // --- Log export: last 7 days of readings + this device's alerts, as CSV / Excel / JSON ---
    // The file is built in the cache first and only then the "Save as" picker opens, so a failed
    // download never leaves an empty file where the user chose to save.
    data class PendingExport(val file: File, val name: String, val format: ExportFormat, val readings: Int, val alerts: Int)

    var exportFormat by mutableStateOf(ExportFormat.CSV)
    var exportBusy by mutableStateOf(false)
        private set
    var exportStatus by mutableStateOf<String?>(null)
        private set
    var exportFailed by mutableStateOf(false)
        private set
    var pendingExport by mutableStateOf<PendingExport?>(null)
        private set

    private val exportRepository = LogExportRepository { preferencesRepository.getSessionToken() }

    fun prepareExport(cacheDir: File) {
        if (exportBusy) return
        val devId = selectedDeviceId.ifBlank { deviceRepository.devices.value.firstOrNull()?.id ?: return }
        val name = deviceRepository.devices.value.find { it.id == devId }?.name ?: "Computer"
        val format = exportFormat
        exportBusy = true
        exportFailed = false
        exportStatus = "Downloading readings…"
        viewModelScope.launch {
            try {
                val data = exportRepository.fetch(devId, name, onProgress = { done, total ->
                    exportStatus = "Downloading… ${done * 100 / total}%"
                })
                val fileName = LogExport.fileName(data, format)
                val file = withContext(Dispatchers.IO) {
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() } // only the newest export is kept
                    File(dir, fileName).also { f -> f.outputStream().use { LogExport.write(data, format, it) } }
                }
                exportStatus = "Choose where to save it…"
                pendingExport = PendingExport(file, fileName, format, data.readings.size, data.alerts.size)
            } catch (e: Exception) {
                exportFailed = true
                exportStatus = e.message ?: "Export failed. Try again."
                exportBusy = false
            }
        }
    }

    /** Called with the place the user picked in "Save as", or null when they backed out. */
    fun finishExport(resolver: android.content.ContentResolver, uri: android.net.Uri?) {
        val pending = pendingExport ?: return
        pendingExport = null
        if (uri == null) {
            exportStatus = "Export cancelled."
            exportBusy = false
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(uri, "wt")?.use { out -> pending.file.inputStream().use { it.copyTo(out) } }
                        ?: throw java.io.IOException("Couldn't open the file to save.")
                }
                exportFailed = false
                exportStatus = "Saved ${pending.name}: ${pending.readings} readings, ${pending.alerts} alerts."
            } catch (e: Exception) {
                exportFailed = true
                exportStatus = "Couldn't save the file: ${e.message ?: "unknown error"}"
            } finally {
                exportBusy = false
            }
        }
    }

    private var loadJob: Job? = null

    private fun loadHistory() {
        // Cancel a slower earlier request so it cannot overwrite the newer selection.
        loadJob?.cancel()
        _summary.value = null // shows the loading state instead of the previous device's numbers
        loadJob = viewModelScope.launch {
            // Opened without a device: use the first of the user's own devices (the screen shows
            // the same fallback), waiting for the list if it is still loading.
            val devId = selectedDeviceId.ifBlank {
                deviceRepository.devices.first { it.isNotEmpty() }.first().id.also { selectedDeviceId = it }
            }
            _summary.value = historyRepository.getHistoryForDevice(devId, selectedDays)
        }
    }
}

