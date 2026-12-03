package com.airtel.monitor.core.di

import android.app.Application
import com.airtel.monitor.core.network.OkHttpRouterTransport
import com.airtel.monitor.core.network.PollingCoordinator
import com.airtel.monitor.core.network.RouterIdentityProbe
import com.airtel.monitor.core.network.RouterProfileCoordinator
import com.airtel.monitor.core.network.RouterProfileResolver
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.RouterTransport
import com.airtel.monitor.core.network.SettingsWriter
import com.airtel.monitor.core.util.OuiVendorLookup
import com.airtel.monitor.data.local.AliasRepository
import com.airtel.monitor.data.local.PreferencesRepository
import com.airtel.monitor.data.local.SharedPreferencesDailyUsageStore
import com.airtel.monitor.data.local.SharedPreferencesMonitorStateStore
import com.airtel.monitor.data.remote.SpeedTestRunner
import com.airtel.monitor.data.repository.DeviceRepository
import com.airtel.monitor.data.repository.FeatureFlagRepository
import com.airtel.monitor.data.repository.LanRepository
import com.airtel.monitor.data.repository.MobileRepository
import com.airtel.monitor.data.repository.SecurityRepository
import com.airtel.monitor.data.repository.SignalRepository
import com.airtel.monitor.data.repository.SmsRepository
import com.airtel.monitor.data.repository.StatusRepository
import com.airtel.monitor.data.repository.SystemRepository
import com.airtel.monitor.data.repository.UssdRepository
import com.airtel.monitor.data.repository.WifiRepository
import com.airtel.monitor.widget.RouterWidgetStore
import com.airtel.monitor.widget.RouterWidgetUpdater
import com.airtel.monitor.widget.WidgetFormatter
import com.airtel.monitor.widget.WidgetSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Hand-written dependency container scoped to Application lifetime. */
class AppContainer(application: Application) {
    private val _statusMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val statusMessages: SharedFlow<String> = _statusMessages.asSharedFlow()

    @Volatile
    private var lastWidgetSnapshot: WidgetSnapshot? = null
    @Volatile
    private var lastWidgetPushMs: Long = 0L

    /** Runs app-lifetime IO work that must outlive the screen that started it. */
    fun launchIo(block: suspend () -> Unit) {
        appScope.launch { block() }
    }

    fun emitStatusMessage(message: String) {
        if (message.isNotBlank()) {
            _statusMessages.tryEmit(message)
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val preferencesRepository = PreferencesRepository(application)
    val aliasRepository = AliasRepository(application)
    val dailyUsageStore = SharedPreferencesDailyUsageStore(application)
    val monitorStateStore = SharedPreferencesMonitorStateStore(application) {
        preferencesRepository.preferencesFlow.value.activeProfileId
    }
    val widgetStore = RouterWidgetStore(application)
    val ouiVendorLookup = OuiVendorLookup.fromAsset(application)

    val transport: RouterTransport = OkHttpRouterTransport()
    val routerIdentityProbe = RouterIdentityProbe(transport)
    val routerSession = RouterSession(
        settings = preferencesRepository,
        transport = transport,
        loginBlockReason = { routerProfiles.loginBlockReason() },
        onLoginSuccess = {
            val prefs = preferencesRepository.preferencesFlow.value
            if (!prefs.onboardingCompleted && prefs.hasSavedPassword) {
                preferencesRepository.updateSettings(onboardingCompleted = true)
            }
        }
    )
    val settingsWriter = SettingsWriter(routerSession)
    val featureFlagRepository: FeatureFlagRepository = FeatureFlagRepository(routerSession) { flags ->
        routerProfiles.onFeatureFlagsLoaded(flags, preferencesRepository.preferencesFlow.value.activeProfileId)
    }

    /** Clears session and all cached per-router repository state (used when switching or re-configuring routers). */
    fun resetRouterCaches() {
        statusRepository.resetState()
        signalRepository.reset()
        wifiRepository.reset()
        mobileRepository.reset()
        lanRepository.reset()
        smsRepository.reset()
        securityRepository.reset()
        lastWidgetSnapshot = null
    }

    val routerProfiles: RouterProfileCoordinator by lazy {
        RouterProfileCoordinator(
            preferences = preferencesRepository,
            dailyUsageStore = dailyUsageStore,
            monitorStateStore = monitorStateStore,
            scope = appScope,
            featureFlags = { featureFlagRepository.flags.value },
            onActiveRouterChanged = {
                resetRouterCaches()
                pollingCoordinator.triggerImmediateRefresh(includeSlow = true)
            },
            identify = { host -> routerIdentityProbe.identify(host) }
        )
    }

    val statusRepository = StatusRepository(
        session = routerSession,
        aliasLookup = aliasRepository,
        dailyUsageStore = dailyUsageStore,
        featureFlagRepository = featureFlagRepository,
        routerModel = { routerProfiles.currentModel() },
        routerHost = { RouterProfileResolver.cleanHost(preferencesRepository.preferencesFlow.value.routerHost) }
    )
    val signalRepository = SignalRepository(routerSession, settingsWriter)
    val deviceRepository = DeviceRepository(statusRepository, aliasRepository, ouiVendorLookup)
    val wifiRepository = WifiRepository(routerSession, settingsWriter) { routerProfiles.currentModel() }
    val mobileRepository = MobileRepository(routerSession, settingsWriter, statusRepository)
    val lanRepository = LanRepository(routerSession, settingsWriter)
    val smsRepository = SmsRepository(
        session = routerSession,
        writer = settingsWriter,
        onUnreadCountSync = { count -> statusRepository.updateSmsUnreadCount(count) }
    )
    val securityRepository = SecurityRepository(routerSession, settingsWriter)
    val systemRepository = SystemRepository(routerSession, settingsWriter) { routerProfiles.currentModel() }
    val ussdRepository = UssdRepository(routerSession, settingsWriter)
    val speedTestRunner = SpeedTestRunner()

    val pollingCoordinator = PollingCoordinator(
        pollIntervalProvider = { (preferencesRepository.pollIntervalSeconds * 1000L).toLong().coerceAtLeast(500L) },
        onNormalTick = { forceSlow ->
            val result = statusRepository.pollFast(forceSlow = forceSlow)
            if (result is RouterResult.Ok) {
                val now = System.currentTimeMillis()
                val enrichedState = result.data.copy(
                    devices = deviceRepository.enrichDevices(result.data.devices)
                )
                val snapshot = WidgetFormatter.buildSnapshot(
                    state = enrichedState,
                    dailyEntries = dailyUsageStore.history.value,
                    nowMillis = now
                )
                val prev = lastWidgetSnapshot
                val changed = prev == null ||
                    prev.networkType != snapshot.networkType ||
                    prev.signalBars != snapshot.signalBars ||
                    prev.rsrpText != snapshot.rsrpText ||
                    prev.monthlyDataText != snapshot.monthlyDataText ||
                    prev.todayDataText != snapshot.todayDataText ||
                    prev.deviceCount != snapshot.deviceCount ||
                    prev.connected != snapshot.connected
                if (changed || (now - lastWidgetPushMs) >= 30_000L) {
                    lastWidgetSnapshot = snapshot
                    lastWidgetPushMs = now
                    widgetStore.save(snapshot)
                    RouterWidgetUpdater.pushUpdate(application)
                }
            }
            result
        },
        onAlignmentTick = { statusRepository.pollAlignment() }
    )

    init {
        // Touch the coordinator so it starts following the active router from launch.
        routerProfiles
    }
}
