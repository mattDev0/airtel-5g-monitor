package com.airtel.monitor.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.airtel.monitor.data.local.DailyUsageStore
import com.airtel.monitor.data.local.PreferencesRepository
import com.airtel.monitor.data.local.SharedPreferencesMonitorStateStore
import com.airtel.monitor.data.model.RouterFeatureFlags
import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.RouterProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the active router in step with the Wi-Fi the phone is on, and keeps per-router state
 * (usage history, monitor state, live caches) pointed at the active router.
 */
class RouterProfileCoordinator(
    private val preferences: PreferencesRepository,
    private val dailyUsageStore: DailyUsageStore,
    private val monitorStateStore: SharedPreferencesMonitorStateStore,
    private val scope: CoroutineScope,
    private val featureFlags: () -> RouterFeatureFlags,
    private val onActiveRouterChanged: () -> Unit,
    /** Reads the model at a gateway without logging in (see [RouterIdentityProbe]); blocking. */
    private val identify: (host: String) -> RouterModel = { RouterModel.UNKNOWN }
) {
    /** Gateway of a Wi-Fi network that belongs to no saved router, so the UI can offer to add it. */
    private val _unknownGateway = MutableStateFlow<String?>(null)
    val unknownGateway: StateFlow<String?> = _unknownGateway.asStateFlow()

    private val switchMutex = Mutex()
    private var watching = false

    @Volatile
    private var appliedId: String? = null

    /** Gateway and model of a router that answered where a saved router of another model lives. */
    @Volatile
    private var mismatch: Pair<String, RouterModel>? = null

    init {
        // Catches active-router changes made outside this class too (onboarding, deleting the active one).
        scope.launch {
            preferences.ensureInitialized()
            preferences.preferencesFlow
                .filter { it.isLoaded }
                .map { it.activeProfileId }
                .distinctUntilChanged()
                .collect { id -> apply(id) }
        }
    }

    /** Points per-router stores at [id] and, on a real change, resets live state. Idempotent. */
    @Synchronized
    private fun apply(id: String) {
        val previous = appliedId
        if (previous == id) return
        appliedId = id
        mismatch = null
        dailyUsageStore.switchProfile(id)
        if (previous != null) onActiveRouterChanged()
    }

    /** The model quirks to apply now: what the router reported this session, else what was stored. */
    fun currentModel(): RouterModel {
        val live = featureFlags().takeIf { it.isLoaded }?.model ?: RouterModel.UNKNOWN
        if (live != RouterModel.UNKNOWN) return live
        return preferences.preferencesFlow.value.activeProfile?.model ?: RouterModel.UNKNOWN
    }

    /** Saves what `cmd 80` reported against the router that was active when it was read. */
    fun onFeatureFlagsLoaded(flags: RouterFeatureFlags, activeIdAtLoad: String) {
        scope.launch {
            if (preferences.preferencesFlow.value.activeProfileId != activeIdAtLoad) return@launch
            preferences.updateProfileDetection(activeIdAtLoad, flags.operator, flags.model)
        }
    }

    /**
     * Matches [gatewayIp] to a saved router and activates it. Returns the matched router, or null when
     * the gateway is unknown (then [unknownGateway] is set) or there is no gateway.
     */
    suspend fun syncToGateway(gatewayIp: String?): RouterProfile? = switchMutex.withLock {
        preferences.ensureInitialized()
        val snapshot = preferences.preferencesFlow.value
        if (gatewayIp.isNullOrBlank()) {
            mismatch = null
            _unknownGateway.value = null
            return@withLock null
        }
        val candidates = RouterProfileResolver.candidates(gatewayIp, snapshot.profiles)
        // Only ask the router who it is when the answer can change the choice: two saved routers share
        // this address, or the one saved here has a known model that a replacement unit wouldn't match.
        val needsIdentity = candidates.size > 1 || candidates.singleOrNull()?.model?.let { it != RouterModel.UNKNOWN } == true
        val live = if (needsIdentity) withContext(Dispatchers.IO) { identify(gatewayIp) } else RouterModel.UNKNOWN
        val match = RouterProfileResolver.pickByModel(candidates, live, snapshot.activeProfileId)
        mismatch = if (match == null && candidates.isNotEmpty()) gatewayIp to live else null
        if (match == null) {
            // Only worth offering once the first router is set up; before that onboarding handles it.
            _unknownGateway.value = gatewayIp.takeIf { snapshot.onboardingCompleted }
            return@withLock null
        }
        _unknownGateway.value = null
        if (match.id != snapshot.activeProfileId) {
            preferences.setActiveProfile(match.id)
        }
        // Apply now rather than waiting for the collector, so a caller that polls next sees the new router.
        apply(match.id)
        match
    }

    /**
     * Non-null while the active router's address is answered by a router of a different model, so the
     * saved login must not be tried there: wrong-password attempts can lock that router's web login.
     */
    fun loginBlockReason(): String? {
        val (gateway, liveModel) = mismatch ?: return null
        val active = preferences.preferencesFlow.value.activeProfile ?: return null
        if (RouterProfileResolver.cleanHost(active.host) != gateway) return null
        if (RouterModel.compatible(active.model, liveModel)) return null
        return "A ${liveModel.displayName} now answers at $gateway. Add it as a new router to sign in."
    }

    suspend fun switchTo(id: String) = switchMutex.withLock {
        preferences.setActiveProfile(id)
        apply(preferences.preferencesFlow.value.activeProfileId)
    }

    /** Removes a router and everything stored for it. */
    suspend fun delete(id: String): Boolean = switchMutex.withLock {
        val result = preferences.deleteProfile(id) ?: return@withLock false
        apply(result.activeProfileId)
        dailyUsageStore.deleteProfileData(id)
        monitorStateStore.deleteProfileData(id)
        result.profiles.none { it.id == id }
    }

    fun dismissUnknownGateway() {
        _unknownGateway.value = null
    }

    /** Clears pending model-mismatch/new-router state after onboarding saves a router login. */
    fun onRouterLoginSaved() {
        mismatch = null
        _unknownGateway.value = null
    }

    /** Follows Wi-Fi changes for the life of the process. */
    fun startWatching(context: Context) {
        if (watching) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        watching = true
        val appContext = context.applicationContext
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var lastNetwork: Network? = null
            private var lastGateway: String? = null

            private fun check(network: Network?, forceReprobe: Boolean = false) {
                val info = GatewayDetector.detect(appContext)
                val gw = info.gatewayIp.takeIf { info.isWifiConnected }
                val networkChanged = network != null && network != lastNetwork
                if (!forceReprobe && !networkChanged && gw == lastGateway) return
                lastNetwork = if (gw != null) network else null
                lastGateway = gw
                scope.launch { syncToGateway(gw) }
            }

            override fun onAvailable(network: Network) = check(network, forceReprobe = true)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = check(network)
            override fun onLost(network: Network) = check(null, forceReprobe = true)
        }
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onFailure { watching = false }
    }
}
