package dev.mattdev0.celldeck

import dev.mattdev0.celldeck.domain.CellDeckRepository
import dev.mattdev0.celldeck.domain.ConnectionStatus
import dev.mattdev0.celldeck.domain.ProfilePersistence
import dev.mattdev0.celldeck.domain.WifiQrFormatter
import dev.mattdev0.celldeck.model.BandLockState
import dev.mattdev0.celldeck.model.CellLockEntry
import dev.mattdev0.celldeck.model.CellLockState
import dev.mattdev0.celldeck.model.ClientDevice
import dev.mattdev0.celldeck.model.DashboardState
import dev.mattdev0.celldeck.model.DiagnosticState
import dev.mattdev0.celldeck.model.NetworkModeOption
import dev.mattdev0.celldeck.model.NetworkModes
import dev.mattdev0.celldeck.model.RouterCapabilities
import dev.mattdev0.celldeck.model.RouterMismatch
import dev.mattdev0.celldeck.model.RouterModel
import dev.mattdev0.celldeck.model.RouterProbeResult
import dev.mattdev0.celldeck.model.RouterProfile
import dev.mattdev0.celldeck.model.SignalState
import dev.mattdev0.celldeck.model.SmsBoxState
import dev.mattdev0.celldeck.model.WifiBandConfig
import dev.mattdev0.celldeck.model.WifiState
import dev.mattdev0.celldeck.net.RouterHttpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

interface FlowCloseable {
    fun close()
}

data class ActionOutcome(
    val ok: Boolean,
    val errorMessage: String? = null,
)

data class ProbeOutcome(
    val probe: RouterProbeResult? = null,
    val errorMessage: String? = null,
)

data class SavedProfilesSnapshot(
    val profiles: List<RouterProfile>,
    val activeId: String? = null,
)

interface IosProfilePersistence {
    suspend fun loadProfiles(): SavedProfilesSnapshot
    suspend fun saveProfiles(profiles: List<RouterProfile>, activeId: String?)
}

/**
 * Swift-friendly facade over [CellDeckRepository] without `kotlin.Result` or `Pair` in public signatures.
 */
class CellDeckIosBridge(
    transport: RouterHttpTransport,
    persistence: IosProfilePersistence,
    nowMs: () -> Long = ::currentEpochMs,
) {
    constructor(
        transport: RouterHttpTransport,
        persistence: IosProfilePersistence,
    ) : this(transport, persistence, ::currentEpochMs)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val repository = CellDeckRepository(
        transport = transport,
        persistence = object : ProfilePersistence {
            override suspend fun loadProfiles(): Pair<List<RouterProfile>, String?> {
                val snap = persistence.loadProfiles()
                return snap.profiles to snap.activeId
            }

            override suspend fun saveProfiles(profiles: List<RouterProfile>, activeId: String?) {
                persistence.saveProfiles(profiles, activeId)
            }
        },
        scope = scope,
        nowMs = nowMs,
    )

    fun observeProfiles(onEach: (List<RouterProfile>) -> Unit): FlowCloseable =
        subscribe(repository.profiles, onEach)

    fun observeActiveProfile(onEach: (RouterProfile?) -> Unit): FlowCloseable =
        subscribe(repository.activeProfile, onEach)

    fun observeMismatch(onEach: (RouterMismatch?) -> Unit): FlowCloseable =
        subscribe(repository.mismatch, onEach)

    fun observeStatus(onEach: (ConnectionStatus) -> Unit): FlowCloseable =
        subscribe(repository.connectionStatus, onEach)

    fun observeStatusMessage(onEach: (String?) -> Unit): FlowCloseable =
        subscribe(repository.statusMessage, onEach)

    fun observeCapabilities(onEach: (RouterCapabilities) -> Unit): FlowCloseable =
        subscribe(repository.capabilities, onEach)

    fun observeDashboard(onEach: (DashboardState) -> Unit): FlowCloseable =
        subscribe(repository.dashboard, onEach)

    fun observeSignal(onEach: (SignalState) -> Unit): FlowCloseable =
        subscribe(repository.signal, onEach)

    fun observeDevices(onEach: (List<ClientDevice>) -> Unit): FlowCloseable =
        subscribe(repository.devices, onEach)

    fun observeWifi(onEach: (WifiState) -> Unit): FlowCloseable =
        subscribe(repository.wifi, onEach)

    fun observeSms(onEach: (SmsBoxState) -> Unit): FlowCloseable =
        subscribe(repository.sms, onEach)

    fun observeDiagnostics(onEach: (DiagnosticState) -> Unit): FlowCloseable =
        subscribe(repository.diagnostics, onEach)

    fun observeBandLock(onEach: (BandLockState?) -> Unit): FlowCloseable =
        subscribe(repository.bandLock, onEach)

    fun observeCellLock(onEach: (CellLockState?) -> Unit): FlowCloseable =
        subscribe(repository.cellLock, onEach)

    fun observeBanner(onEach: (String?) -> Unit): FlowCloseable =
        subscribe(repository.actionBanner, onEach)

    suspend fun initialize() = repository.initialize()

    fun startPolling(intervalMs: Long = 3_000L) = repository.startPolling(intervalMs)

    fun stopPolling() = repository.stopPolling()

    fun clearBanner() = repository.clearBanner()

    suspend fun probeHost(host: String): ProbeOutcome =
        repository.probeHost(host).fold(
            onSuccess = { ProbeOutcome(probe = it) },
            onFailure = { ProbeOutcome(errorMessage = it.message ?: "Router probe failed") },
        )

    suspend fun saveAndSelectProfile(profile: RouterProfile, verifyLogin: Boolean = true): ActionOutcome =
        repository.saveAndSelectProfile(profile, verifyLogin).toOutcome("Failed to save router")

    suspend fun selectProfile(profileId: String) = repository.selectProfile(profileId)

    suspend fun deleteProfile(profileId: String) = repository.deleteProfile(profileId)

    suspend fun onNetworkChanged(gatewayHost: String?) = repository.onNetworkChanged(gatewayHost)

    suspend fun refreshHome() = repository.refreshHome()

    suspend fun refreshSignal() = repository.refreshSignal()

    suspend fun refreshWifi(): ActionOutcome =
        repository.refreshWifi().map { Unit }.toOutcome("Failed to load Wi-Fi settings")

    suspend fun saveWifiConfig(config: WifiBandConfig): ActionOutcome =
        repository.saveWifiConfig(config).toOutcome("Failed to save Wi-Fi settings")

    suspend fun toggleMobileData(enabled: Boolean): ActionOutcome =
        repository.toggleMobileData(enabled).toOutcome("Failed to toggle mobile data")

    suspend fun setNetworkMode(modeCode: String): ActionOutcome =
        repository.setNetworkMode(modeCode).toOutcome("Failed to change network mode")

    suspend fun rebootRouter(): ActionOutcome =
        repository.rebootRouter().toOutcome("Failed to reboot router")

    suspend fun refreshSms(): ActionOutcome =
        repository.refreshSms().map { Unit }.toOutcome("Failed to load SMS")

    suspend fun markSmsRead(index: Int) {
        repository.markSmsRead(index)
    }

    suspend fun sendSms(phoneNumber: String, text: String): ActionOutcome =
        repository.sendSms(phoneNumber, text).toOutcome("Failed to send SMS")

    suspend fun deleteSms(index: Int?, isOutbox: Boolean, deleteAll: Boolean = false): ActionOutcome =
        repository.deleteSms(index, isOutbox, deleteAll).toOutcome("Failed to delete SMS")

    fun startPing(host: String, count: Int = 4) = repository.startPing(host, count)

    fun startTraceroute(host: String) = repository.startTraceroute(host)

    fun stopDiagnostic() = repository.stopDiagnostic()

    fun clearDiagnostic() = repository.clearDiagnostic()

    suspend fun saveBandLock(state: BandLockState): ActionOutcome =
        repository.saveBandLock(state).toOutcome("Failed to update band lock")

    suspend fun saveCellLock(isNr: Boolean, enabled: Boolean, entries: List<CellLockEntry>): ActionOutcome =
        repository.saveCellLock(isNr, enabled, entries).toOutcome("Failed to update cell lock")

    fun networkModeOptions(model: RouterModel): List<NetworkModeOption> =
        NetworkModes.optionsFor(model)

    fun formatWifiQr(config: WifiBandConfig): String =
        WifiQrFormatter.format(config)

    fun dispose() {
        repository.stopPolling()
        scope.cancel()
    }

    private fun <T> subscribe(flow: StateFlow<T>, onEach: (T) -> Unit): FlowCloseable {
        val job: Job = scope.launch {
            flow.collect { value -> onEach(value) }
        }
        return object : FlowCloseable {
            override fun close() {
                job.cancel()
            }
        }
    }

    private fun Result<Unit>.toOutcome(defaultError: String): ActionOutcome = fold(
        onSuccess = { ActionOutcome(ok = true) },
        onFailure = { ActionOutcome(ok = false, errorMessage = it.message ?: defaultError) },
    )
}
