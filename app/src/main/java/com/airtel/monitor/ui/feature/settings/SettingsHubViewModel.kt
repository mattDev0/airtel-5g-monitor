package com.airtel.monitor.ui.feature.settings

import kotlinx.coroutines.withContext
import com.airtel.monitor.data.model.RouterProfile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.airtel.monitor.core.datastore.AppPreferencesSnapshot
import com.airtel.monitor.core.datastore.SpeedUnitPreference
import com.airtel.monitor.core.datastore.ThemePreference
import com.airtel.monitor.core.di.AppContainer
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.errorMessage
import com.airtel.monitor.data.model.LanConfig
import com.airtel.monitor.data.model.MobileAdvancedConfig
import com.airtel.monitor.data.model.NetworkModeCatalog
import com.airtel.monitor.data.model.RouterFeatureFlags
import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.RouterState
import com.airtel.monitor.data.model.WifiAdvancedBandConfig
import com.airtel.monitor.data.model.WifiBandDetails
import com.airtel.monitor.data.model.WifiPower411Config
import com.airtel.monitor.data.model.WifiRadioConfig
import com.airtel.monitor.data.repository.LanRepository
import com.airtel.monitor.data.repository.MobileRepository
import com.airtel.monitor.data.repository.WifiRepository
import com.airtel.monitor.data.repository.WifiRepository.WifiBand
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ActiveSettingsSheet {
    EDIT_WIFI_24G,
    EDIT_WIFI_5G,
    WIFI_QR,
    WIFI_ADVANCED,
    MOBILE_NETWORK_MODE,
    LAN_DHCP
}

data class SettingsHubUiState(
    val routers: List<RouterProfile> = emptyList(),
    val activeRouterId: String = "",
    val routerHost: String = "192.168.1.1",
    val username: String = "root",
    val pollIntervalSeconds: Float = 2.0f,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val speedUnitPreference: SpeedUnitPreference = SpeedUnitPreference.MBPS,
    val maskSensitive: Boolean = true,
    val backgroundMonitorEnabled: Boolean = false,
    val notifyQuotaWarning: Boolean = true,
    val notifyNewSms: Boolean = true,
    val notifyNewDevice: Boolean = false,
    val notifyUnreachable: Boolean = true,
    val showConnectionDialog: Boolean = false,
    val activeSheet: ActiveSettingsSheet? = null,
    val routerModel: RouterModel = RouterModel.UNKNOWN,
    val featureFlags: RouterFeatureFlags = RouterFeatureFlags(),
    val wifiRadioConfig: WifiRadioConfig = WifiRadioConfig(),
    val wifiBandDetails: WifiBandDetails = WifiBandDetails(),
    val wifiAdv24g: WifiAdvancedBandConfig? = null,
    val wifiAdv5g: WifiAdvancedBandConfig? = null,
    val wifiPower411: WifiPower411Config? = null,
    val wifiLoaded: Boolean = false,
    val wifiRadioLoading: Boolean = false,
    val wifiRadioSaving: Boolean = false,
    val wifiRadioMessage: String? = null,
    val wifiRadioIsError: Boolean = false,
    val networkModeSummary: String = "--",
    val networkModeLabel: String = "--",
    val roamingEnabled: Boolean = false,
    val lteCaEnabled: Boolean = true,
    val nrCaEnabled: Boolean = true,
    val mobileAdvanced: MobileAdvancedConfig = MobileAdvancedConfig(),
    val mobileAdvancedLoading: Boolean = false,
    val mobileSaving: Boolean = false,
    val mobileMessage: String? = null,
    val mobileIsError: Boolean = false,
    val lanConfig: LanConfig = LanConfig(),
    val lanLoaded: Boolean = false,
    val lanLoading: Boolean = false,
    val lanSaving: Boolean = false,
    val lanMessage: String? = null,
    val lanIsError: Boolean = false
)

class SettingsHubViewModel internal constructor(
    preferencesFlow: Flow<AppPreferencesSnapshot>,
    private val storedPasswordProvider: () -> String,
    private val updatePreferences: (
        host: String?,
        user: String?,
        pass: String?,
        interval: Float?,
        themeMode: ThemePreference?,
        speedUnit: SpeedUnitPreference?,
        maskSensitive: Boolean?
    ) -> Unit,
    private val resetStatusState: () -> Unit,
    routerStateFlow: Flow<RouterState?>,
    private val wifiRepository: WifiRepository,
    private val lanRepository: LanRepository,
    private val mobileRepository: MobileRepository,
    private val emitStatusMessage: (String) -> Unit,
    private val onIntervalChanged: () -> Unit,
    private val triggerRefresh: (Boolean) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val updateNotificationPrefs: (
        bgMonitor: Boolean?,
        quota: Boolean?,
        sms: Boolean?,
        device: Boolean?,
        unreachable: Boolean?
    ) -> Unit = { _, _, _, _, _ -> },
    private val featureFlagsFlow: Flow<RouterFeatureFlags> = flowOf(RouterFeatureFlags()),
    private val ensureFlagsLoaded: () -> RouterFeatureFlags = { RouterFeatureFlags() },
    private val deleteRouter: suspend (id: String) -> Boolean = { false }
) : ViewModel() {

    /** Removes a saved router that isn't the active one, with its stored history. */
    fun removeRouter(id: String) {
        if (id == uiState.value.activeRouterId) return
        viewModelScope.launch {
            val removed = withContext(ioDispatcher) { deleteRouter(id) }
            emitStatusMessage(if (removed) "Router removed" else "Couldn't remove that router")
        }
    }


    constructor(container: AppContainer) : this(
        preferencesFlow = container.preferencesRepository.preferencesFlow,
        storedPasswordProvider = { container.preferencesRepository.password },
        updatePreferences = { host, user, pass, interval, theme, speedUnit, mask ->
            container.preferencesRepository.updateSettings(
                host = host,
                user = user,
                pass = pass,
                interval = interval,
                themeMode = theme,
                speedUnit = speedUnit,
                maskSensitive = mask
            )
        },
        resetStatusState = { container.resetRouterCaches() },
        routerStateFlow = container.statusRepository.routerState,
        wifiRepository = container.wifiRepository,
        lanRepository = container.lanRepository,
        mobileRepository = container.mobileRepository,
        emitStatusMessage = container::emitStatusMessage,
        onIntervalChanged = { container.pollingCoordinator.onIntervalChanged() },
        triggerRefresh = { includeSlow -> container.pollingCoordinator.triggerImmediateRefresh(includeSlow) },
        updateNotificationPrefs = { bgMonitor, quota, sms, device, unreachable ->
            container.preferencesRepository.updateSettings(
                backgroundMonitorEnabled = bgMonitor,
                notifyQuotaWarning = quota,
                notifyNewSms = sms,
                notifyNewDevice = device,
                notifyUnreachable = unreachable
            )
        },
        featureFlagsFlow = container.featureFlagRepository.flags,
        ensureFlagsLoaded = {
            container.featureFlagRepository.ensureLoaded().getOrNull()
                ?: container.featureFlagRepository.flags.value
        },
        deleteRouter = { id -> container.routerProfiles.delete(id) }
    )

    private val local = MutableStateFlow(LocalSettingsState())
    private var loadedProfileId: String? = null

    init {
        viewModelScope.launch {
            var lastId: String? = null
            preferencesFlow.collect { prefs ->
                val id = prefs.activeProfileId
                if (lastId != null && lastId != id) {
                    loadedProfileId = null
                    local.update {
                        it.copy(
                            wifiLoaded = false,
                            wifiRadioMessage = null,
                            wifiRadioIsError = false,
                            mobileMessage = null,
                            mobileIsError = false,
                            lanLoaded = false,
                            lanMessage = null,
                            lanIsError = false
                        )
                    }
                }
                lastId = id
            }
        }
    }

    private data class WifiCoreTuple(
        val router: RouterState?,
        val cfg: WifiRadioConfig?,
        val details: WifiBandDetails?
    )

    private data class WifiAdvTuple(
        val adv24: WifiAdvancedBandConfig?,
        val adv5: WifiAdvancedBandConfig?,
        val pwr411: WifiPower411Config?
    )

    private val wifiCoreFlow = combine(
        routerStateFlow,
        wifiRepository.config,
        wifiRepository.bandDetails
    ) { router, wifiCfg, wifiDetails ->
        WifiCoreTuple(router, wifiCfg, wifiDetails)
    }

    private val wifiAdvFlow = combine(
        wifiRepository.adv24g,
        wifiRepository.adv5g,
        wifiRepository.power411
    ) { adv24, adv5, pwr411 ->
        WifiAdvTuple(adv24, adv5, pwr411)
    }

    private val routerAndWifiFlow = combine(wifiCoreFlow, wifiAdvFlow) { core, adv ->
        core to adv
    }

    private val mobileRepoFlow = combine(
        mobileRepository.advancedConfig,
        featureFlagsFlow
    ) { mobAdv, flags ->
        mobAdv to flags
    }

    private data class RepoConfigsTuple(
        val lan: LanConfig?,
        val loc: LocalSettingsState
    )

    private val repoConfigsFlow = combine(
        lanRepository.lanConfig,
        local
    ) { lan, loc ->
        RepoConfigsTuple(lan, loc)
    }

    val uiState: StateFlow<SettingsHubUiState> = combine(
        preferencesFlow,
        routerAndWifiFlow,
        mobileRepoFlow,
        repoConfigsFlow
    ) { prefs, wifiPair, (mobAdv, flags), repoTuple ->
        val (wifiCore, wifiAdv) = wifiPair
        val (router, wifiCfg, wifiDetails) = wifiCore
        val (adv24, adv5, pwr411) = wifiAdv
        val (lan, loc) = repoTuple
        val effectiveRouter = router ?: RouterState()
        val modeSummary = buildNetworkModeSummary(effectiveRouter)
        val effectiveAdv = mobAdv ?: MobileAdvancedConfig(
            networkMode = effectiveRouter.networkModeInfo.networkMode,
            roamingEnabled = effectiveRouter.networkModeInfo.roamingEnable,
            lteCaEnabled = effectiveRouter.networkModeInfo.lteCa,
            nrCaEnabled = effectiveRouter.networkModeInfo.nrCa,
            availableModes = NetworkModeCatalog.availableOptions(flags.aeraId, ""),
            plmnLocked = flags.lockPlmnFlag
        )
        val modeLabel = NetworkModeCatalog.labelFor(effectiveAdv.networkMode, effectiveAdv.availableModes)

        SettingsHubUiState(
            routers = prefs.profiles,
            activeRouterId = prefs.activeProfileId,
            routerHost = prefs.routerHost,
            username = prefs.username,
            pollIntervalSeconds = prefs.pollIntervalSeconds,
            themePreference = prefs.themeMode,
            speedUnitPreference = prefs.speedUnit,
            maskSensitive = prefs.maskSensitive,
            backgroundMonitorEnabled = prefs.backgroundMonitorEnabled,
            notifyQuotaWarning = prefs.notifyQuotaWarning,
            notifyNewSms = prefs.notifyNewSms,
            notifyNewDevice = prefs.notifyNewDevice,
            notifyUnreachable = prefs.notifyUnreachable,
            showConnectionDialog = loc.showConnectionDialog,
            activeSheet = loc.activeSheet,
            routerModel = flags.takeIf { it.isLoaded && it.model != RouterModel.UNKNOWN }?.model
                ?: prefs.activeProfile?.model
                ?: RouterModel.UNKNOWN,
            featureFlags = flags,
            wifiRadioConfig = wifiCfg ?: WifiRadioConfig(),
            wifiBandDetails = wifiDetails ?: WifiBandDetails(),
            wifiAdv24g = adv24,
            wifiAdv5g = adv5,
            wifiPower411 = pwr411,
            wifiLoaded = wifiDetails != null || loc.wifiLoaded,
            wifiRadioLoading = loc.wifiRadioLoading,
            wifiRadioSaving = loc.wifiRadioSaving,
            wifiRadioMessage = loc.wifiRadioMessage,
            wifiRadioIsError = loc.wifiRadioIsError,
            networkModeSummary = modeSummary,
            networkModeLabel = modeLabel,
            roamingEnabled = mobAdv?.roamingEnabled ?: effectiveRouter.networkModeInfo.roamingEnable,
            lteCaEnabled = mobAdv?.lteCaEnabled ?: effectiveRouter.networkModeInfo.lteCa,
            nrCaEnabled = mobAdv?.nrCaEnabled ?: effectiveRouter.networkModeInfo.nrCa,
            mobileAdvanced = effectiveAdv,
            mobileAdvancedLoading = loc.mobileAdvancedLoading,
            mobileSaving = loc.mobileSaving,
            mobileMessage = loc.mobileMessage,
            mobileIsError = loc.mobileIsError,
            lanConfig = lan ?: LanConfig(),
            lanLoaded = lan != null || loc.lanLoaded,
            lanLoading = loc.lanLoading,
            lanSaving = loc.lanSaving,
            lanMessage = loc.lanMessage,
            lanIsError = loc.lanIsError
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsHubUiState())

    /** Settings load on open rather than running background timers for static config pages. */
    fun ensureLoadedOnOpen() {
        val activeId = uiState.value.activeRouterId
        if (loadedProfileId == activeId) return
        loadedProfileId = activeId
        refreshAllSettings()
    }

    fun refreshAllSettings() {
        loadWifiRadios()
        loadMobileAdvanced()
        loadDns()
    }

    fun openConnectionDialog() {
        local.update { it.copy(showConnectionDialog = true) }
    }

    fun dismissConnectionDialog() {
        local.update { it.copy(showConnectionDialog = false) }
    }

    fun openSheet(sheet: ActiveSettingsSheet) {
        val clearWifi = sheet in setOf(
            ActiveSettingsSheet.EDIT_WIFI_24G,
            ActiveSettingsSheet.EDIT_WIFI_5G,
            ActiveSettingsSheet.WIFI_ADVANCED
        )
        val clearMobile = sheet == ActiveSettingsSheet.MOBILE_NETWORK_MODE
        val clearLan = sheet == ActiveSettingsSheet.LAN_DHCP
        local.update {
            it.copy(
                activeSheet = sheet,
                wifiRadioMessage = if (clearWifi) null else it.wifiRadioMessage,
                wifiRadioIsError = if (clearWifi) false else it.wifiRadioIsError,
                mobileMessage = if (clearMobile) null else it.mobileMessage,
                mobileIsError = if (clearMobile) false else it.mobileIsError,
                lanMessage = if (clearLan) null else it.lanMessage,
                lanIsError = if (clearLan) false else it.lanIsError
            )
        }
        when (sheet) {
            ActiveSettingsSheet.EDIT_WIFI_24G,
            ActiveSettingsSheet.EDIT_WIFI_5G,
            ActiveSettingsSheet.WIFI_QR -> if (!uiState.value.wifiLoaded) loadWifiRadios()
            ActiveSettingsSheet.WIFI_ADVANCED -> loadWifiAdvanced()
            ActiveSettingsSheet.MOBILE_NETWORK_MODE -> loadMobileAdvanced()
            ActiveSettingsSheet.LAN_DHCP -> if (!uiState.value.lanLoaded) loadDns()
        }
    }

    fun dismissSheet() {
        local.update { it.copy(activeSheet = null) }
    }

    fun emitFeedback(message: String) {
        emitStatusMessage(message)
    }

    fun storedPassword(): String = storedPasswordProvider()

    fun saveConnectionSettings(host: String, user: String, pass: String, interval: Float) {
        val cleanHost = host.trim().removePrefix("http://").removePrefix("https://").removeSuffix("/")
        updatePreferences(
            cleanHost,
            user.trim(),
            pass,
            interval.coerceIn(0.5f, 10.0f),
            null,
            null,
            null
        )
        resetStatusState()
        local.update {
            it.copy(
                showConnectionDialog = false,
                wifiLoaded = false,
                lanLoaded = false
            )
        }
        emitStatusMessage("Settings saved. Reconnecting...")
        onIntervalChanged()
        triggerRefresh(true)
        refreshAllSettings()
    }

    fun setThemePreference(theme: ThemePreference) {
        updatePreferences(null, null, null, null, theme, null, null)
    }

    fun setSpeedUnitPreference(unit: SpeedUnitPreference) {
        updatePreferences(null, null, null, null, null, unit, null)
    }

    fun setMaskSensitive(mask: Boolean) {
        updatePreferences(null, null, null, null, null, null, mask)
    }

    fun setBackgroundMonitoring(enabled: Boolean) {
        updateNotificationPrefs(enabled, null, null, null, null)
    }

    fun setNotifyQuotaWarning(enabled: Boolean) {
        updateNotificationPrefs(null, enabled, null, null, null)
    }

    fun setNotifyNewSms(enabled: Boolean) {
        updateNotificationPrefs(null, null, enabled, null, null)
    }

    fun setNotifyNewDevice(enabled: Boolean) {
        updateNotificationPrefs(null, null, null, enabled, null)
    }

    fun setNotifyUnreachable(enabled: Boolean) {
        updateNotificationPrefs(null, null, null, null, enabled)
    }

    fun loadWifiRadios() {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(wifiRadioLoading = true, wifiRadioMessage = null, wifiRadioIsError = false) }
            val res = wifiRepository.loadWifiBandDetails()
            local.update {
                it.copy(
                    wifiRadioLoading = false,
                    wifiLoaded = it.wifiLoaded || res is RouterResult.Ok,
                    wifiRadioMessage = if (res is RouterResult.Ok) null else "Could not read Wi-Fi configuration",
                    wifiRadioIsError = res !is RouterResult.Ok
                )
            }
        }
    }

    fun saveWifiBandConfig(
        band: WifiBand,
        ssid: String,
        key: String,
        authenticationType: String,
        visibleBroadcast: Boolean,
        wifiSames: Boolean?,
        applySameToBothBands: Boolean
    ) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(wifiRadioSaving = true, wifiRadioMessage = null, wifiRadioIsError = false) }
            val res = wifiRepository.saveWifiBandConfig(
                band = band,
                ssid = ssid,
                key = key,
                authenticationType = authenticationType,
                visibleBroadcast = visibleBroadcast,
                wifiSames = wifiSames,
                applySameToBothBands = applySameToBothBands
            )
            when (res) {
                is RouterResult.Ok -> {
                    val targetMsg = if (applySameToBothBands) {
                        "Updated 2.4 GHz & 5 GHz Wi-Fi"
                    } else {
                        "Updated ${band.label} Wi-Fi"
                    }
                    local.update {
                        it.copy(
                            wifiRadioSaving = false,
                            wifiLoaded = true,
                            activeSheet = null,
                            wifiRadioMessage = targetMsg,
                            wifiRadioIsError = false
                        )
                    }
                    emitStatusMessage(targetMsg)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    local.update { it.copy(wifiRadioSaving = false, wifiRadioMessage = err, wifiRadioIsError = true) }
                }
            }
        }
    }

    fun loadWifiAdvanced() {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(wifiRadioLoading = true, wifiRadioMessage = null, wifiRadioIsError = false) }
            val flags = ensureFlagsLoaded()
            val r24 = wifiRepository.loadWifiAdvanced(WifiBand.BAND_24G)
            val r5 = wifiRepository.loadWifiAdvanced(WifiBand.BAND_5G)
            if (flags.wifiPowerCmd411Available) {
                wifiRepository.loadWifiPower411()
            }
            val err = when {
                r24 is RouterResult.Ok || r5 is RouterResult.Ok -> null
                r24 !is RouterResult.Ok -> r24.errorMessage()
                else -> r5.errorMessage()
            }
            local.update { it.copy(wifiRadioLoading = false, wifiRadioMessage = err, wifiRadioIsError = err != null) }
        }
    }

    fun saveWifiAdvanced(band: WifiBand, config: WifiAdvancedBandConfig) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(wifiRadioSaving = true, wifiRadioMessage = null, wifiRadioIsError = false) }
            val res = wifiRepository.saveWifiAdvanced(band, config)
            when (res) {
                is RouterResult.Ok -> {
                    val msg = "Updated ${band.label} advanced radio settings"
                    local.update { it.copy(wifiRadioSaving = false, wifiRadioMessage = msg, wifiRadioIsError = false) }
                    emitStatusMessage(msg)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    local.update { it.copy(wifiRadioSaving = false, wifiRadioMessage = err, wifiRadioIsError = true) }
                }
            }
        }
    }

    fun saveWifiPower411(txPower: String) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(wifiRadioSaving = true, wifiRadioMessage = null, wifiRadioIsError = false) }
            val res = wifiRepository.saveWifiPower411(txPower)
            when (res) {
                is RouterResult.Ok -> {
                    val msg = "Updated Wi-Fi TX coverage ($txPower%)"
                    local.update { it.copy(wifiRadioSaving = false, wifiRadioMessage = msg, wifiRadioIsError = false) }
                    emitStatusMessage(msg)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    local.update { it.copy(wifiRadioSaving = false, wifiRadioMessage = err, wifiRadioIsError = true) }
                }
            }
        }
    }

    fun loadMobileAdvanced() {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(mobileAdvancedLoading = true) }
            val flags = ensureFlagsLoaded()
            val res = mobileRepository.loadMobileAdvanced(flags)
            local.update {
                it.copy(
                    mobileAdvancedLoading = false,
                    mobileMessage = if (res is RouterResult.Ok) it.mobileMessage else res.errorMessage(),
                    mobileIsError = if (res is RouterResult.Ok) it.mobileIsError else true
                )
            }
        }
    }

    fun setNetworkMode(modeCode: String) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(mobileSaving = true, mobileMessage = null, mobileIsError = false) }
            val flags = ensureFlagsLoaded()
            when (val res = mobileRepository.setNetworkMode(modeCode, flags)) {
                is RouterResult.Ok -> {
                    val label = NetworkModeCatalog.labelFor(res.data.networkMode, res.data.availableModes)
                    val msg = "Network mode set to $label"
                    local.update { it.copy(mobileSaving = false, activeSheet = null, mobileMessage = msg, mobileIsError = false) }
                    emitStatusMessage(msg)
                    triggerRefresh(true)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    local.update { it.copy(mobileSaving = false, mobileMessage = err, mobileIsError = true) }
                }
            }
        }
    }

    fun setDataRoaming(enabled: Boolean) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(mobileSaving = true, mobileMessage = null, mobileIsError = false) }
            val state = if (enabled) "enabled" else "disabled"
            val res = mobileRepository.setDataRoaming(enabled).let { r ->
                when (r) {
                    is RouterResult.Ok -> RouterResult.Ok("Data roaming $state")
                    is RouterResult.NotLoggedIn -> r
                    is RouterResult.LimitedAccess -> r
                    is RouterResult.Unreachable -> r
                    is RouterResult.BadResponse -> r
                }
            }
            handleMobileResult(res)
            triggerRefresh(true)
        }
    }

    fun setCarrierAggregation(lteCa: Boolean? = null, nrCa: Boolean? = null) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(mobileSaving = true, mobileMessage = null, mobileIsError = false) }
            val res = mobileRepository.setCarrierAggregation(lteCa = lteCa, nrCa = nrCa).let { r ->
                when (r) {
                    is RouterResult.Ok -> RouterResult.Ok("Carrier aggregation updated")
                    is RouterResult.NotLoggedIn -> r
                    is RouterResult.LimitedAccess -> r
                    is RouterResult.Unreachable -> r
                    is RouterResult.BadResponse -> r
                }
            }
            handleMobileResult(res)
            triggerRefresh(true)
        }
    }

    private fun handleMobileResult(res: RouterResult<String>) {
        when (res) {
            is RouterResult.Ok -> {
                local.update { it.copy(mobileSaving = false, mobileMessage = res.data, mobileIsError = false) }
                emitStatusMessage(res.data)
            }
            else -> {
                val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                local.update { it.copy(mobileSaving = false, mobileMessage = err, mobileIsError = true) }
            }
        }
    }

    fun loadDns() {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(lanLoading = true, lanMessage = null, lanIsError = false) }
            val res = lanRepository.loadLanConfig()
            local.update {
                it.copy(
                    lanLoading = false,
                    lanLoaded = it.lanLoaded || res is RouterResult.Ok,
                    lanMessage = if (res is RouterResult.Ok) null else "Could not retrieve LAN / DNS settings",
                    lanIsError = res !is RouterResult.Ok
                )
            }
        }
    }

    fun saveDns(primary: String, secondary: String) {
        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(lanSaving = true, lanMessage = null, lanIsError = false) }
            val res = lanRepository.saveDns(primary, secondary)
            when (res) {
                is RouterResult.Ok -> {
                    lanRepository.loadLanConfig()
                    val msg = "DNS updated and confirmed by router"
                    local.update { it.copy(lanSaving = false, lanLoaded = true, lanMessage = msg, lanIsError = false) }
                    emitStatusMessage(msg)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    local.update { it.copy(lanSaving = false, lanMessage = err, lanIsError = true) }
                    loadDns()
                }
            }
        }
    }

    fun saveLanDhcpSettings(
        lanIp: String,
        netMask: String,
        dhcpEnabled: Boolean,
        ipBegin: String,
        ipEnd: String,
        expireTime: String,
        primaryDns: String,
        secondaryDns: String,
        updateHostIfChanged: Boolean
    ) {
        val currentHost = uiState.value.routerHost
        val cleanNewIp = lanIp.trim()
        val hostChanged = cleanNewIp != currentHost

        viewModelScope.launch(ioDispatcher) {
            local.update { it.copy(lanSaving = true, lanMessage = null, lanIsError = false) }
            val res = lanRepository.saveLanDhcpSettings(
                lanIp = cleanNewIp,
                netMask = netMask,
                dhcpEnabled = dhcpEnabled,
                ipBegin = ipBegin,
                ipEnd = ipEnd,
                expireTime = expireTime,
                primaryDns = primaryDns,
                secondaryDns = secondaryDns
            )
            when (res) {
                is RouterResult.Ok -> {
                    if (hostChanged && updateHostIfChanged) {
                        updatePreferences(cleanNewIp, null, null, null, null, null, null)
                        resetStatusState()
                        triggerRefresh(true)
                    }
                    val msg = if (hostChanged && updateHostIfChanged) {
                        "LAN saved and router host updated to $cleanNewIp"
                    } else {
                        "LAN & DHCP settings updated"
                    }
                    local.update {
                        it.copy(
                            lanSaving = false,
                            lanLoaded = true,
                            activeSheet = null,
                            lanMessage = msg,
                            lanIsError = false
                        )
                    }
                    emitStatusMessage(msg)
                }
                else -> {
                    val err = (res as? RouterResult.LimitedAccess)?.message ?: res.errorMessage()
                    if (hostChanged && updateHostIfChanged && res is RouterResult.Unreachable) {
                        updatePreferences(cleanNewIp, null, null, null, null, null, null)
                        resetStatusState()
                        triggerRefresh(true)
                    }
                    local.update { it.copy(lanSaving = false, lanMessage = err, lanIsError = true) }
                }
            }
        }
    }

    private fun buildNetworkModeSummary(router: RouterState): String {
        val mode = router.cellular.networkType.ifBlank { router.networkModeInfo.networkMode }.ifBlank { "--" }
        val is5gActive = mode.contains("5G", ignoreCase = true)
        val nrMode = if (is5gActive) {
            when (router.networkModeInfo.mode5g) {
                "0" -> "5G mode: SA + NSA"
                "1" -> "5G mode: SA"
                "2" -> "5G mode: NSA"
                else -> ""
            }
        } else {
            ""
        }
        val ca = buildList {
            if (router.networkModeInfo.lteCa) add("LTE CA")
            if (router.networkModeInfo.nrCa) add("NR CA")
        }.joinToString(" · ")
        return listOf(mode, nrMode, ca).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "--" }
    }

    private data class LocalSettingsState(
        val showConnectionDialog: Boolean = false,
        val activeSheet: ActiveSettingsSheet? = null,
        val wifiLoaded: Boolean = false,
        val wifiRadioLoading: Boolean = false,
        val wifiRadioSaving: Boolean = false,
        val wifiRadioMessage: String? = null,
        val wifiRadioIsError: Boolean = false,
        val mobileAdvancedLoading: Boolean = false,
        val mobileSaving: Boolean = false,
        val mobileMessage: String? = null,
        val mobileIsError: Boolean = false,
        val lanLoaded: Boolean = false,
        val lanLoading: Boolean = false,
        val lanSaving: Boolean = false,
        val lanMessage: String? = null,
        val lanIsError: Boolean = false
    )

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsHubViewModel(container) }
        }
    }
}
