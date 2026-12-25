package com.pcmonitor.app.ui.screens.alerts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pcmonitor.app.data.model.Alert
import com.pcmonitor.app.data.model.AlertSeverity
import com.pcmonitor.app.data.repository.AlertRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AlertFilter { ALL, WARNING, CRITICAL, OFFLINE }

data class AlertsUiState(
    val alerts: List<Alert> = emptyList(),
    val filteredAlerts: List<Alert> = emptyList(),
    val currentFilter: AlertFilter = AlertFilter.ALL,
    val unreadCount: Int = 0,
    val loadState: com.pcmonitor.app.data.repository.LoadState = com.pcmonitor.app.data.repository.LoadState.LOADING
)

/** Title and line for an empty alert list: only a list that really loaded can say "all normal". */
fun alertsEmptyText(state: com.pcmonitor.app.data.repository.LoadState, filter: AlertFilter): Pair<String, String> = when (state) {
    com.pcmonitor.app.data.repository.LoadState.LOADING -> "Loading alerts…" to "Checking with Vitals."
    com.pcmonitor.app.data.repository.LoadState.FAILED -> "Couldn't load alerts" to "Check your connection. Vitals will try again in a few seconds."
    com.pcmonitor.app.data.repository.LoadState.LOADED ->
        if (filter == AlertFilter.ALL) "No alerts" to "Nothing has crossed your limits."
        else "No alerts in this category" to "Nothing of this kind has crossed your limits."
}

class AlertsViewModel(
    private val alertRepository: AlertRepository
) : ViewModel() {

    var currentFilter by mutableStateOf(AlertFilter.ALL)
        private set

    // The filter is a flow too, so picking a chip recomputes the list (Compose state read inside
    // `combine` is not observed: the list only changed when a new alert arrived).
    private val filterFlow = MutableStateFlow(AlertFilter.ALL)

    val uiState: StateFlow<AlertsUiState> = combine(alertRepository.alerts, filterFlow, alertRepository.loadState) { alerts, currentFilter, loadState ->
        val filtered = when (currentFilter) {
            AlertFilter.ALL -> alerts
            AlertFilter.WARNING -> alerts.filter { it.severity == AlertSeverity.WARNING }
            AlertFilter.CRITICAL -> alerts.filter { it.severity == AlertSeverity.CRITICAL }
            AlertFilter.OFFLINE -> alerts.filter { it.severity == AlertSeverity.OFFLINE }
        }
        AlertsUiState(
            alerts = alerts,
            filteredAlerts = filtered,
            currentFilter = currentFilter,
            unreadCount = alerts.count { !it.isRead },
            loadState = loadState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AlertsUiState()
    )

    fun onFilterSelected(filter: AlertFilter) {
        currentFilter = filter
        filterFlow.value = filter
    }

    fun markAsRead(alertId: String) {
        viewModelScope.launch {
            alertRepository.markAsRead(alertId)
        }
    }

    fun clearAlert(alertId: String) {
        viewModelScope.launch {
            alertRepository.clearAlert(alertId)
        }
    }

    fun clearAllAlerts() {
        viewModelScope.launch {
            alertRepository.clearAllAlerts()
        }
    }
}

