package com.airtel.monitor.ui.feature.system

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.airtel.monitor.core.datastore.AppPreferencesSnapshot
import com.airtel.monitor.core.datastore.SpeedUnitPreference
import com.airtel.monitor.core.di.AppContainer
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.network.RouterSession
import com.airtel.monitor.core.network.errorMessage
import com.airtel.monitor.core.util.SensitiveFormatters
import com.airtel.monitor.data.model.AboutRouterInfo
import com.airtel.monitor.data.model.DiagnosisMode
import com.airtel.monitor.data.model.DiagnosisState
import com.airtel.monitor.data.model.LogGrade
import com.airtel.monitor.data.model.LogSettingsConfig
import com.airtel.monitor.data.model.ScheduledRebootConfig
import com.airtel.monitor.data.model.SpeedTestPhase
import com.airtel.monitor.data.model.SpeedTestProgress
import com.airtel.monitor.data.remote.SpeedTestRunner
import com.airtel.monitor.data.repository.SystemRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ActiveSystemSheet {
    SCHEDULED_REBOOT,
    LOGS
}

data class SystemToolsUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val aboutInfo: AboutRouterInfo? = null,
    val routerTime: String = "",
    val maskSensitive: Boolean = true,
    val speedUnit: SpeedUnitPreference = SpeedUnitPreference.MBPS,
    val revealedFields: Set<String> = emptySet(),
    val scheduledReboot: ScheduledRebootConfig? = null,
    val rebootScheduleSaving: Boolean = false,
    val logSettings: LogSettingsConfig? = null,
    val logSettingsAccessDenied: Boolean = false,
    val sysLogLines: List<String> = emptyList(),
    val logsLoading: Boolean = false,
    val logsSaving: Boolean = false,
    val logsError: String? = null,
    val speedTest: SpeedTestProgress = SpeedTestProgress(),
    val diagnosisState: DiagnosisState = DiagnosisState(),
    val rebooting: Boolean = false,
    val activeSheet: ActiveSystemSheet? = null
)

class SystemToolsViewModel(
    private val systemRepository: SystemRepository,
    private val preferencesFlow: Flow<AppPreferencesSnapshot>,
    private val routerSession: RouterSession,
    private val speedTestRunner: SpeedTestRunner,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onStatusMessage: (String) -> Unit
) : ViewModel() {

    private val _uiState = MutableStateFlow(SystemToolsUiState(isLoading = true))
    val uiState: StateFlow<SystemToolsUiState> = _uiState.asStateFlow()

    private var speedTestJob: Job? = null
    private var diagnosisJob: Job? = null

    init {
        viewModelScope.launch {
            preferencesFlow.collect { prefs ->
                _uiState.update {
                    it.copy(
                        maskSensitive = prefs.maskSensitive,
                        speedUnit = prefs.speedUnit
                    )
                }
            }
        }
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val (aboutRes, timeRes, scheduleRes, logCfgRes) = withContext(ioDispatcher) {
                listOf(
                    systemRepository.loadAboutInfo(),
                    systemRepository.loadRouterTime(),
                    systemRepository.loadScheduledReboot(),
                    systemRepository.loadLogSettings()
                )
            }
            @Suppress("UNCHECKED_CAST")
            val typedAbout = aboutRes as RouterResult<AboutRouterInfo>
            @Suppress("UNCHECKED_CAST")
            val typedTime = timeRes as RouterResult<String>
            @Suppress("UNCHECKED_CAST")
            val typedSchedule = scheduleRes as RouterResult<ScheduledRebootConfig>
            @Suppress("UNCHECKED_CAST")
            val typedLogCfg = logCfgRes as RouterResult<LogSettingsConfig>

            val primaryError = when {
                typedAbout is RouterResult.NotLoggedIn -> typedAbout.errorMessage()
                typedAbout is RouterResult.Unreachable -> typedAbout.errorMessage()
                else -> null
            }

            _uiState.update { state ->
                state.copy(
                    isLoading = false,
                    errorMessage = primaryError,
                    aboutInfo = (typedAbout as? RouterResult.Ok)?.data ?: state.aboutInfo,
                    routerTime = (typedTime as? RouterResult.Ok)?.data ?: state.routerTime,
                    scheduledReboot = (typedSchedule as? RouterResult.Ok)?.data ?: state.scheduledReboot,
                    logSettings = (typedLogCfg as? RouterResult.Ok)?.data ?: state.logSettings,
                    logSettingsAccessDenied = typedLogCfg is RouterResult.LimitedAccess
                )
            }
        }
    }

    fun toggleReveal(fieldKey: String) {
        _uiState.update { state ->
            val next = if (fieldKey in state.revealedFields) {
                state.revealedFields - fieldKey
            } else {
                state.revealedFields + fieldKey
            }
            state.copy(revealedFields = next)
        }
    }

    fun openSheet(sheet: ActiveSystemSheet) {
        _uiState.update { it.copy(activeSheet = sheet, logsError = null) }
        if (sheet == ActiveSystemSheet.LOGS) loadSysLog()
    }

    fun dismissSheet() {
        _uiState.update { it.copy(activeSheet = null, logsError = null) }
    }

    fun saveScheduledReboot(
        config: ScheduledRebootConfig,
        onError: (String) -> Unit
    ) {
        if (_uiState.value.rebootScheduleSaving) return
        viewModelScope.launch {
            _uiState.update { it.copy(rebootScheduleSaving = true) }
            val res = withContext(ioDispatcher) { systemRepository.saveScheduledReboot(config) }
            when (res) {
                is RouterResult.Ok -> {
                    _uiState.update {
                        it.copy(
                            rebootScheduleSaving = false,
                            scheduledReboot = res.data,
                            activeSheet = null
                        )
                    }
                    onStatusMessage(
                        if (res.data.enabled) "Scheduled reboot saved"
                        else "Scheduled reboot disabled"
                    )
                }
                else -> {
                    _uiState.update { it.copy(rebootScheduleSaving = false) }
                    onError(res.errorMessage())
                }
            }
        }
    }

    fun loadSysLog() {
        viewModelScope.launch {
            _uiState.update { it.copy(logsLoading = true, logsError = null) }
            val (cfgRes, logRes) = withContext(ioDispatcher) {
                systemRepository.loadLogSettings() to systemRepository.loadSysLog()
            }
            _uiState.update { state ->
                state.copy(
                    logsLoading = false,
                    logSettings = (cfgRes as? RouterResult.Ok)?.data ?: state.logSettings,
                    logSettingsAccessDenied = cfgRes is RouterResult.LimitedAccess,
                    sysLogLines = (logRes as? RouterResult.Ok)?.data ?: state.sysLogLines,
                    logsError = if (logRes is RouterResult.Ok) null else logRes.errorMessage()
                )
            }
        }
    }

    fun saveLogSettings(
        grade: LogGrade,
        sizeKbRaw: String,
        onError: (String) -> Unit
    ) {
        val validationErr = SensitiveFormatters.validateLogSizeKb(sizeKbRaw)
        if (validationErr != null) {
            onError(validationErr)
            return
        }
        val sizeKb = sizeKbRaw.trim().toInt()
        viewModelScope.launch {
            _uiState.update { it.copy(logsSaving = true, logsError = null) }
            val res = withContext(ioDispatcher) { systemRepository.saveLogSettings(grade, sizeKb) }
            when (res) {
                is RouterResult.Ok -> {
                    _uiState.update { it.copy(logsSaving = false, logSettings = res.data) }
                    onStatusMessage("Log settings saved")
                }
                else -> {
                    _uiState.update { it.copy(logsSaving = false) }
                    onError(res.errorMessage())
                }
            }
        }
    }

    fun clearSysLog() {
        if (_uiState.value.logsSaving) return
        viewModelScope.launch {
            _uiState.update { it.copy(logsSaving = true, logsError = null) }
            val res = withContext(ioDispatcher) { systemRepository.clearSysLog() }
            when (res) {
                is RouterResult.Ok -> {
                    val reload = withContext(ioDispatcher) { systemRepository.loadSysLog() }
                    _uiState.update {
                        it.copy(
                            logsSaving = false,
                            sysLogLines = (reload as? RouterResult.Ok)?.data ?: emptyList()
                        )
                    }
                    onStatusMessage("System logs cleared")
                }
                else -> {
                    _uiState.update { it.copy(logsSaving = false, logsError = res.errorMessage()) }
                    onStatusMessage(res.errorMessage())
                }
            }
        }
    }

    fun rebootRouter() {
        if (_uiState.value.rebooting) return
        viewModelScope.launch {
            _uiState.update { it.copy(rebooting = true) }
            val res = withContext(ioDispatcher) { systemRepository.reboot() }
            when (res) {
                is RouterResult.Ok -> {
                    routerSession.resetSession()
                    _uiState.update { it.copy(rebooting = false) }
                    onStatusMessage("Reboot command sent. Router will be back in 1–2 minutes.")
                }
                is RouterResult.Unreachable -> {
                    routerSession.resetSession()
                    _uiState.update { it.copy(rebooting = false) }
                    onStatusMessage("Reboot sent (connection dropped as expected).")
                }
                else -> {
                    _uiState.update { it.copy(rebooting = false) }
                    onStatusMessage(res.errorMessage().ifEmpty { "Reboot command rejected by router." })
                }
            }
        }
    }

    fun setDiagnosisMode(mode: DiagnosisMode) {
        if (_uiState.value.diagnosisState.isRunning) return
        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(mode = mode, error = null)) }
    }

    fun setDiagnosisTarget(target: String) {
        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(target = target, error = null)) }
    }

    fun setDiagnosisPingTimes(times: Int) {
        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(pingTimes = times)) }
    }

    fun startDiagnosis() {
        if (diagnosisJob?.isActive == true) return
        val current = _uiState.value.diagnosisState
        val target = current.target.trim()
        if (target.isEmpty()) {
            _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(error = "Target address cannot be blank")) }
            return
        }

        diagnosisJob = viewModelScope.launch(ioDispatcher) {
            _uiState.update {
                it.copy(
                    diagnosisState = it.diagnosisState.copy(
                        isRunning = true,
                        output = "Starting ${current.mode.name.lowercase()} to $target...\n",
                        error = null
                    )
                )
            }

            if (current.mode == DiagnosisMode.PING) {
                val startRes = systemRepository.startPing(target, current.pingTimes)
                if (startRes !is RouterResult.Ok) {
                    failDiagnosis(startRes.errorMessage().ifEmpty { "Failed to start ping" })
                    return@launch
                }
                var lastOutput = ""
                var pollCount = 0
                while (isActive && _uiState.value.diagnosisState.isRunning && pollCount < 60) {
                    delay(1000)
                    pollCount++
                    val out = systemRepository.getPingOutput()
                    if (out.isNotEmpty() && out != lastOutput) {
                        lastOutput = out
                        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(output = out)) }
                    }
                    if (out.contains("statistic") || out.contains("Network is unreachable") || out.contains("100% packet loss")) {
                        break
                    }
                }
                systemRepository.stopPing()
            } else {
                val startRes = systemRepository.startTrace(target)
                if (startRes !is RouterResult.Ok) {
                    failDiagnosis(startRes.errorMessage().ifEmpty { "Failed to start traceroute" })
                    return@launch
                }
                var lastOutput = ""
                var pollCount = 0
                while (isActive && _uiState.value.diagnosisState.isRunning && pollCount < 90) {
                    delay(1500)
                    pollCount++
                    val out = systemRepository.getTraceOutput()
                    if (out.isNotEmpty() && out != lastOutput) {
                        lastOutput = out
                        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(output = out)) }
                    }
                    if (pollCount > 1 && !systemRepository.isTraceRunning()) break
                }
                systemRepository.stopTrace()
            }
            _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(isRunning = false)) }
        }
    }

    private fun failDiagnosis(message: String) {
        _uiState.update {
            it.copy(diagnosisState = it.diagnosisState.copy(isRunning = false, error = message))
        }
    }

    fun stopDiagnosis() {
        val wasRunning = _uiState.value.diagnosisState.isRunning
        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(isRunning = false)) }
        diagnosisJob?.cancel()
        diagnosisJob = null
        if (wasRunning) {
            viewModelScope.launch(ioDispatcher) {
                systemRepository.stopPing()
                systemRepository.stopTrace()
            }
        }
    }

    fun clearDiagnosisOutput() {
        _uiState.update { it.copy(diagnosisState = it.diagnosisState.copy(output = "", error = null)) }
    }

    fun startSpeedTest() {
        if (speedTestJob?.isActive == true) return
        speedTestJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    speedTest = SpeedTestProgress(
                        phase = SpeedTestPhase.PING,
                        progressFraction = 0.05f,
                        statusLabel = "Measuring ping..."
                    )
                )
            }
            try {
                val res = speedTestRunner.run { label, fraction, pingMs, jitterMs, dlMbps, ulMbps ->
                    val phase = when {
                        ulMbps != null -> SpeedTestPhase.UPLOAD
                        dlMbps != null -> SpeedTestPhase.DOWNLOAD
                        else -> SpeedTestPhase.PING
                    }
                    _uiState.update { state ->
                        state.copy(
                            speedTest = SpeedTestProgress(
                                phase = phase,
                                progressFraction = fraction,
                                pingMs = pingMs,
                                jitterMs = jitterMs,
                                downloadMbps = dlMbps,
                                uploadMbps = ulMbps,
                                statusLabel = label
                            )
                        )
                    }
                }
                when (res) {
                    is SpeedTestRunner.Result.Success -> {
                        _uiState.update {
                            it.copy(
                                speedTest = SpeedTestProgress(
                                    phase = SpeedTestPhase.COMPLETE,
                                    progressFraction = 1f,
                                    pingMs = res.pingMs,
                                    jitterMs = res.jitterMs,
                                    downloadMbps = res.downloadMbps,
                                    uploadMbps = res.uploadMbps,
                                    statusLabel = "Complete"
                                )
                            )
                        }
                    }
                    is SpeedTestRunner.Result.Error -> {
                        _uiState.update { state ->
                            state.copy(
                                speedTest = state.speedTest.copy(
                                    phase = SpeedTestPhase.ERROR,
                                    errorMessage = res.message,
                                    statusLabel = "Failed"
                                )
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        speedTest = state.speedTest.copy(
                            phase = SpeedTestPhase.CANCELLED,
                            statusLabel = "Cancelled"
                        )
                    )
                }
            }
        }
    }

    fun cancelSpeedTest() {
        speedTestJob?.cancel()
        speedTestJob = null
    }

    override fun onCleared() {
        speedTestJob?.cancel()
        diagnosisJob?.cancel()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SystemToolsViewModel(
                    systemRepository = container.systemRepository,
                    preferencesFlow = container.preferencesRepository.preferencesFlow,
                    routerSession = container.routerSession,
                    speedTestRunner = container.speedTestRunner,
                    onStatusMessage = container::emitStatusMessage
                )
            }
        }
    }
}
