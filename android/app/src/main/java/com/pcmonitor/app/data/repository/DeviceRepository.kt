package com.pcmonitor.app.data.repository

import com.pcmonitor.app.data.model.Device
import com.pcmonitor.app.data.model.HardwareStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Whether [DeviceRepository.devices] is the signed-in account's real list yet. */
enum class DeviceListState { LOADING, LOADED, FAILED }

interface DeviceRepository {
    val devices: StateFlow<List<Device>>
    /** LOADING until the server has answered for this account; an empty list then means "no computers". */
    val listState: StateFlow<DeviceListState>
    fun getDevice(deviceId: String): Flow<Device?>
    /** The device whose screen is open: it gets live (1 s) data; the others refresh every 15 s. */
    fun setActiveDevice(deviceId: String)
    /** The device's screen closed: stop polling it every second (no-op if another one is open now). */
    fun clearActiveDevice(deviceId: String)
    /**
     * A device list (Home, Devices) is on screen: every paired computer streams live data while
     * at least one list is visible. Calls are counted, so each `true` needs a matching `false`.
     */
    fun setListVisible(visible: Boolean)
    suspend fun addDevice(device: Device)
    suspend fun removeDevice(deviceId: String)
    suspend fun updateDeviceStats(deviceId: String, stats: HardwareStats)
    suspend fun setDeviceOnline(deviceId: String, isOnline: Boolean)
    fun getOnlineDeviceCount(): Flow<Int>
    fun getOfflineDeviceCount(): Flow<Int>
    fun getCriticalDeviceCount(): Flow<Int>
    /** Re-fetch the device list now (pull-to-refresh, home-screen widget). */
    suspend fun refresh()
    /** Owner only: accounts the computer is shared with. */
    suspend fun getShares(deviceId: String): Result<List<com.pcmonitor.app.data.model.DeviceShare>>
    /** Owner only: remove one account's access. */
    suspend fun removeShare(deviceId: String, userId: String): Result<Unit>

    /** Owner: a code another account types to see this computer. */
    suspend fun createShareCode(deviceId: String): Result<com.pcmonitor.app.data.model.ShareCode>

    /** Someone else's share code: adds their computer to this account. */
    suspend fun redeemShareCode(code: String): Result<com.pcmonitor.app.data.model.ShareRedeemed>
    suspend fun startMockSimulation()
    suspend fun stopMockSimulation()
}

