package com.airtel.monitor.ui.feature.devices

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.airtel.monitor.core.di.AppContainer
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.errorMessage
import com.airtel.monitor.core.util.Phase71Validators
import com.airtel.monitor.data.model.DeviceFilter
import com.airtel.monitor.data.model.DeviceItem
import com.airtel.monitor.data.model.DevicePresenceFilter
import com.airtel.monitor.data.model.DeviceSort
import com.airtel.monitor.data.model.MacFilterRule
import com.airtel.monitor.data.model.MacFilterSnapshot
import com.airtel.monitor.data.model.RouterFeatureFlags
import com.airtel.monitor.data.model.StaticDhcpLease
import com.airtel.monitor.data.repository.DeviceRepository
import com.airtel.monitor.data.repository.LanRepository
import com.airtel.monitor.data.repository.SecurityRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class DevicesUiState(
    val filteredDevices: List<DeviceItem> = emptyList(),
    val totalCount: Int = 0,
    val onlineCount: Int = 0,
    val offlineCount: Int = 0,
    val wifi5gCount: Int = 0,
    val wifi24gCount: Int = 0,
    val lanCount: Int = 0,
    val presenceFilter: DevicePresenceFilter = DevicePresenceFilter.ALL,
    val filterMode: DeviceFilter = DeviceFilter.ALL,
    val sortMode: DeviceSort = DeviceSort.SPEED,
    val searchQuery: String = "",
    val selectedDevice: DeviceItem? = null,
    val renameTarget: DeviceItem? = null,
    val featureFlags: RouterFeatureFlags = RouterFeatureFlags(),
    val staticLeases: List<StaticDhcpLease> = emptyList(),
    val staticLeasesSaving: Boolean = false,
    val macFilter: MacFilterSnapshot = MacFilterSnapshot(),
    val macFilterSaving: Boolean = false,
    val macFilterAccessDenied: Boolean = false,
    val maskSensitive: Boolean = true
) {
    fun isMacReserved(mac: String): Boolean {
        val norm = Phase71Validators.normalizeMac(mac) ?: return false
        return staticLeases.any { it.mac.equals(norm, ignoreCase = true) }
    }

    fun isMacBlocked(mac: String): Boolean {
        val norm = Phase71Validators.normalizeMac(mac) ?: return false
        return if (macFilter.acceptAllIpv4) {
            macFilter.rules.any {
                it.enableRule && !it.enableLink && it.mac.equals(norm, ignoreCase = true)
            }
        } else {
            macFilter.rules.none {
                it.enableRule && it.enableLink && it.mac.equals(norm, ignoreCase = true)
            }
        }
    }
}

class DevicesViewModel(
    private val deviceRepository: DeviceRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onRefreshRequest: () -> Unit = {},
    private val onStatusMessage: (String) -> Unit = {},
    private val lanRepository: LanRepository? = null,
    private val securityRepository: SecurityRepository? = null,
    private val featureFlagsFlow: StateFlow<RouterFeatureFlags> = MutableStateFlow(RouterFeatureFlags()),
    private val ensureFeatureFlagsLoaded: suspend () -> Unit = {},
    private val maskSensitiveFlow: Flow<Boolean> = MutableStateFlow(true),
    private val activeProfileIdFlow: Flow<String> = MutableStateFlow("")
) : ViewModel() {

    constructor(container: AppContainer) : this(
        deviceRepository = container.deviceRepository,
        ioDispatcher = Dispatchers.IO,
        onRefreshRequest = { container.pollingCoordinator.triggerImmediateRefresh(includeSlow = false) },
        onStatusMessage = container::emitStatusMessage,
        lanRepository = container.lanRepository,
        securityRepository = container.securityRepository,
        featureFlagsFlow = container.featureFlagRepository.flags,
        ensureFeatureFlagsLoaded = { container.featureFlagRepository.ensureLoaded() },
        maskSensitiveFlow = container.preferencesRepository.preferencesFlow.map { it.maskSensitive },
        activeProfileIdFlow = container.preferencesRepository.preferencesFlow.map { it.activeProfileId }
    )

    private val local = MutableStateFlow(LocalDevicesState())
    private val emptyLeasesFlow = MutableStateFlow<List<StaticDhcpLease>>(emptyList())
    private val emptyMacFlow = MutableStateFlow(MacFilterSnapshot())
    private var flagsLoaded = false
    private var staticLeasesLoaded = false
    private var macFilterLoaded = false

    init {
        viewModelScope.launch {
            var lastId: String? = null
            activeProfileIdFlow.collect { id ->
                if (lastId != null && lastId != id) {
                    flagsLoaded = false
                    staticLeasesLoaded = false
                    macFilterLoaded = false
                    local.update { it.copy(selectedKey = null, macFilterAccessDenied = false) }
                }
                lastId = id
            }
        }
        viewModelScope.launch {
            deviceRepository.devices.collect { allDevices ->
                val selected = local.value.selectedKey
                if (selected != null && allDevices.none { deviceKey(it) == selected }) {
                    local.update { it.copy(selectedKey = null) }
                }
            }
        }
    }

    private val policyCombinedFlow = combine(
        lanRepository?.staticLeases ?: emptyLeasesFlow,
        securityRepository?.macFilter ?: emptyMacFlow,
        featureFlagsFlow,
        maskSensitiveFlow
    ) { leases, mac, flags, maskSensitive ->
        PolicyState(
            leases = leases,
            macFilter = mac,
            featureFlags = flags,
            maskSensitive = maskSensitive
        )
    }

    val uiState: StateFlow<DevicesUiState> = combine(
        deviceRepository.devices,
        policyCombinedFlow,
        local
    ) { allDevices, policies, loc ->
        val filtered = filterAndSort(
            all = allDevices,
            presenceFilter = loc.presenceFilter,
            filterMode = loc.filterMode,
            sortMode = loc.sortMode,
            searchQuery = loc.searchQuery
        )
        val onlineCount = allDevices.count { it.isOnline }
        val offlineCount = allDevices.size - onlineCount
        val wifi5gCount = allDevices.count { it.band.contains("5 GHz", ignoreCase = true) }
        val wifi24gCount = allDevices.count { it.band.contains("2.4 GHz", ignoreCase = true) }
        val lanCount = allDevices.count { it.isLanBand() }
        val selected = loc.selectedKey?.let { key ->
            allDevices.firstOrNull { deviceKey(it) == key }
        }
        DevicesUiState(
            filteredDevices = filtered,
            totalCount = allDevices.size,
            onlineCount = onlineCount,
            offlineCount = offlineCount,
            wifi5gCount = wifi5gCount,
            wifi24gCount = wifi24gCount,
            lanCount = lanCount,
            presenceFilter = loc.presenceFilter,
            filterMode = loc.filterMode,
            sortMode = loc.sortMode,
            searchQuery = loc.searchQuery,
            selectedDevice = selected,
            renameTarget = loc.renameTarget,
            featureFlags = policies.featureFlags,
            staticLeases = policies.leases,
            staticLeasesSaving = loc.staticLeasesSaving,
            macFilter = policies.macFilter,
            macFilterSaving = loc.macFilterSaving,
            macFilterAccessDenied = loc.macFilterAccessDenied,
            maskSensitive = policies.maskSensitive
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DevicesUiState())

    fun ensurePoliciesLoaded() {
        if (!flagsLoaded) {
            viewModelScope.launch(ioDispatcher) {
                ensureFeatureFlagsLoaded()
                flagsLoaded = true
            }
        }
        if (lanRepository != null && !staticLeasesLoaded) loadStaticLeases()
        if (securityRepository != null && !macFilterLoaded) loadMacFilter()
    }

    fun setPresenceFilter(filter: DevicePresenceFilter) {
        local.update { it.copy(presenceFilter = filter) }
    }

    fun setFilter(filter: DeviceFilter) {
        local.update { it.copy(filterMode = filter) }
    }

    fun setSort(sort: DeviceSort) {
        local.update { it.copy(sortMode = sort) }
    }

    fun setSearchQuery(query: String) {
        local.update { it.copy(searchQuery = query) }
    }

    fun clearFilters() {
        local.update {
            it.copy(
                presenceFilter = DevicePresenceFilter.ALL,
                filterMode = DeviceFilter.ALL,
                searchQuery = ""
            )
        }
    }

    fun selectDevice(device: DeviceItem) {
        local.update { it.copy(selectedKey = deviceKey(device)) }
    }

    fun dismissDetailSheet() {
        local.update { it.copy(selectedKey = null) }
    }

    fun openRenameDialog(device: DeviceItem) {
        local.update { it.copy(renameTarget = device) }
    }

    fun dismissRenameDialog() {
        local.update { it.copy(renameTarget = null) }
    }

    /** Loads reservations so the list can badge reserved devices. */
    private fun loadStaticLeases() {
        val repo = lanRepository ?: return
        viewModelScope.launch {
            val res = withContext(ioDispatcher) { repo.loadStaticLeases() }
            if (res is RouterResult.Ok) staticLeasesLoaded = true
        }
    }

    fun reserveStaticIpForDevice(device: DeviceItem) {
        val repo = lanRepository ?: return
        val normMac = Phase71Validators.normalizeMac(device.mac)
        if (normMac == null || device.ip.isBlank()) {
            onStatusMessage("Error: device IP or MAC is missing")
            return
        }
        if (local.value.staticLeasesSaving) return
        viewModelScope.launch {
            local.update { it.copy(staticLeasesSaving = true) }
            val current = withContext(ioDispatcher) {
                repo.loadStaticLeases().getOrNull() ?: uiState.value.staticLeases
            }
            val updated = current.filterNot {
                it.mac.equals(normMac, ignoreCase = true) || it.ip == device.ip.trim()
            } + StaticDhcpLease(ip = device.ip.trim(), mac = normMac)
            val res = withContext(ioDispatcher) {
                repo.saveStaticLeases(
                    leases = updated,
                    syncIpMacBinding = uiState.value.featureFlags.dhcpIpMacBindingSync
                )
            }
            local.update { it.copy(staticLeasesSaving = false) }
            if (res is RouterResult.Ok) {
                onStatusMessage("Reserved ${device.ip.trim()} for ${device.alias}")
            } else {
                onStatusMessage("Error: ${res.errorMessage()}")
            }
        }
    }

    /** Loads the MAC filter so the list can badge blocked devices. */
    private fun loadMacFilter() {
        val repo = securityRepository ?: return
        viewModelScope.launch {
            when (withContext(ioDispatcher) { repo.loadMacFilter() }) {
                is RouterResult.Ok -> {
                    macFilterLoaded = true
                    local.update { it.copy(macFilterAccessDenied = false) }
                }
                is RouterResult.LimitedAccess -> {
                    macFilterLoaded = true
                    local.update { it.copy(macFilterAccessDenied = true) }
                }
                else -> Unit
            }
        }
    }

    fun toggleBlockDevice(device: DeviceItem) {
        val repo = securityRepository ?: return
        val normMac = Phase71Validators.normalizeMac(device.mac)
        if (normMac == null) {
            onStatusMessage("Error: invalid device MAC address")
            return
        }
        if (local.value.macFilterSaving) return
        viewModelScope.launch {
            local.update { it.copy(macFilterSaving = true) }
            val current = withContext(ioDispatcher) {
                repo.loadMacFilter().getOrNull() ?: uiState.value.macFilter
            }
            val acceptAll = current.acceptAllIpv4
            val wasBlocked = if (acceptAll) {
                current.rules.any { it.enableRule && !it.enableLink && it.mac.equals(normMac, ignoreCase = true) }
            } else {
                current.rules.none { it.enableRule && it.enableLink && it.mac.equals(normMac, ignoreCase = true) }
            }
            val nextRules = if (acceptAll) {
                if (wasBlocked) {
                    current.rules.filterNot { it.mac.equals(normMac, ignoreCase = true) }
                } else {
                    current.rules.filterNot { it.mac.equals(normMac, ignoreCase = true) && it.ippro == "IPV4" } +
                        MacFilterRule(
                            mac = normMac,
                            remark = device.alias.trim().take(32),
                            ippro = "IPV4",
                            enableRule = true,
                            enableLink = false
                        )
                }
            } else {
                if (wasBlocked) {
                    current.rules.filterNot { it.mac.equals(normMac, ignoreCase = true) && it.ippro == "IPV4" } +
                        MacFilterRule(
                            mac = normMac,
                            remark = device.alias.trim().take(32),
                            ippro = "IPV4",
                            enableRule = true,
                            enableLink = true
                        )
                } else {
                    current.rules.filterNot { it.mac.equals(normMac, ignoreCase = true) }
                }
            }
            val res = withContext(ioDispatcher) {
                repo.saveMacFilterRules(rules = nextRules, acceptAllOverride = acceptAll)
            }
            local.update {
                it.copy(
                    macFilterSaving = false,
                    macFilterAccessDenied = it.macFilterAccessDenied || res is RouterResult.LimitedAccess
                )
            }
            when (res) {
                is RouterResult.Ok -> onStatusMessage(
                    if (wasBlocked) "Unblocked ${device.alias}" else "Blocked ${device.alias}"
                )
                is RouterResult.LimitedAccess -> onStatusMessage("This router login can't change MAC filtering")
                else -> onStatusMessage("Error: ${res.errorMessage()}")
            }
        }
    }

    fun saveAlias(device: DeviceItem, alias: String) {
        val cleaned = alias.trim()
        viewModelScope.launch(ioDispatcher) {
            deviceRepository.saveAlias(device, cleaned)
            dismissRenameDialog()
            onRefreshRequest()
            onStatusMessage("Device renamed to \"$cleaned\"")
        }
    }

    fun clearAlias(device: DeviceItem) {
        viewModelScope.launch(ioDispatcher) {
            deviceRepository.clearAlias(device)
            onRefreshRequest()
            onStatusMessage("Restored router name for ${device.hostname}")
        }
    }

    fun emitFeedback(message: String) {
        onStatusMessage(message)
    }

    internal fun filterAndSort(
        all: List<DeviceItem>,
        presenceFilter: DevicePresenceFilter,
        filterMode: DeviceFilter,
        sortMode: DeviceSort,
        searchQuery: String
    ): List<DeviceItem> {
        val byPresence = when (presenceFilter) {
            DevicePresenceFilter.ALL -> all
            DevicePresenceFilter.ONLINE -> all.filter { it.isOnline }
            DevicePresenceFilter.OFFLINE -> all.filter { !it.isOnline }
        }

        val byBand = when (filterMode) {
            DeviceFilter.ALL -> byPresence
            DeviceFilter.WIFI_5G -> byPresence.filter { it.band.contains("5 GHz", ignoreCase = true) }
            DeviceFilter.WIFI_24G -> byPresence.filter { it.band.contains("2.4 GHz", ignoreCase = true) }
            DeviceFilter.LAN -> byPresence.filter { it.isLanBand() }
        }

        val searched = if (searchQuery.isBlank()) {
            byBand
        } else {
            val q = searchQuery.trim().lowercase()
            byBand.filter { d ->
                d.alias.lowercase().contains(q) ||
                    d.hostname.lowercase().contains(q) ||
                    d.ip.contains(q) ||
                    d.ipv6.lowercase().contains(q) ||
                    d.mac.lowercase().contains(q) ||
                    d.vendor.lowercase().contains(q) ||
                    d.ssid.lowercase().contains(q) ||
                    (d.isPrivateMac && "private randomized".contains(q))
            }
        }

        return when (sortMode) {
            DeviceSort.SPEED -> searched.sortedWith(
                compareByDescending<DeviceItem> { it.isOnline }
                    .thenByDescending { it.txRateMbps.toDoubleOrNull() ?: it.rxRateMbps.toDoubleOrNull() ?: -1.0 }
                    .thenBy { it.alias.lowercase() }
            )
            DeviceSort.SIGNAL -> searched.sortedWith(
                compareByDescending<DeviceItem> { it.isOnline }
                    .thenByDescending { it.signalPercent }
                    .thenBy { it.alias.lowercase() }
            )
            DeviceSort.NAME -> searched.sortedBy { it.alias.lowercase() }
            DeviceSort.IP -> searched.sortedWith { a, b -> compareIps(a.ip, b.ip) }
        }
    }

    private fun DeviceItem.isLanBand(): Boolean =
        band.contains("LAN", ignoreCase = true) || band.contains("Ethernet", ignoreCase = true)

    private fun deviceKey(device: DeviceItem): String =
        device.mac.ifBlank { device.ip }

    private fun compareIps(ipA: String, ipB: String): Int {
        val partsA = ipA.split(".").mapNotNull { it.toIntOrNull() }
        val partsB = ipB.split(".").mapNotNull { it.toIntOrNull() }
        if (partsA.size == 4 && partsB.size == 4) {
            for (i in 0 until 4) {
                val c = partsA[i].compareTo(partsB[i])
                if (c != 0) return c
            }
        }
        return ipA.compareTo(ipB)
    }

    private data class PolicyState(
        val leases: List<StaticDhcpLease> = emptyList(),
        val macFilter: MacFilterSnapshot = MacFilterSnapshot(),
        val featureFlags: RouterFeatureFlags = RouterFeatureFlags(),
        val maskSensitive: Boolean = true
    )

    private data class LocalDevicesState(
        val presenceFilter: DevicePresenceFilter = DevicePresenceFilter.ALL,
        val filterMode: DeviceFilter = DeviceFilter.ALL,
        val sortMode: DeviceSort = DeviceSort.SPEED,
        val searchQuery: String = "",
        val selectedKey: String? = null,
        val renameTarget: DeviceItem? = null,
        val staticLeasesSaving: Boolean = false,
        val macFilterSaving: Boolean = false,
        val macFilterAccessDenied: Boolean = false
    )

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { DevicesViewModel(container) }
        }
    }
}
