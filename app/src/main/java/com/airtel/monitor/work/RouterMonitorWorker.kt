package com.airtel.monitor.work

import com.airtel.monitor.data.model.RouterOperator
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.airtel.monitor.AirtelMonitorApplication
import com.airtel.monitor.core.network.GatewayDetector
import com.airtel.monitor.core.network.RouterResult
import com.airtel.monitor.core.notifications.RouterNotificationHelper
import com.airtel.monitor.domain.MonitorAlertConfig
import com.airtel.monitor.domain.MonitorAlertEvaluator
import com.airtel.monitor.domain.MonitorObservation
import com.airtel.monitor.widget.RouterWidgetUpdater
import com.airtel.monitor.widget.WidgetFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class RouterMonitorWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? AirtelMonitorApplication ?: return@withContext Result.success()
        val container = app.container
        container.preferencesRepository.ensureInitialized()
        val prefs = container.preferencesRepository.preferencesFlow.value
        val isImmediateRefresh = inputData.getBoolean(KEY_IMMEDIATE_WIDGET_REFRESH, false)

        if (!prefs.backgroundMonitorEnabled && !isImmediateRefresh) {
            return@withContext Result.success()
        }

        val wifiInfo = GatewayDetector.detect(applicationContext)
        // Pick the saved router that owns this Wi-Fi (switching to it if needed). On a gateway no saved
        // router matches, skip: it's not one of ours. If the gateway can't be read, fall back to the
        // old subnet check against the active router.
        val onRouterWifi = if (!wifiInfo.isWifiConnected) {
            false
        } else if (wifiInfo.gatewayIp.isNullOrBlank()) {
            GatewayDetector.isOnExpectedRouterWifi(
                wifiConnected = true,
                gatewayIp = null,
                configuredHost = prefs.routerHost
            )
        } else {
            container.routerProfiles.syncToGateway(wifiInfo.gatewayIp) != null
        }

        // Never count unreachable failures or hit LAN router when not connected to the router's Wi-Fi.
        if (!onRouterWifi) {
            if (isImmediateRefresh) {
                container.widgetStore.markDisconnected()
                RouterWidgetUpdater.pushUpdate(applicationContext)
            }
            return@withContext Result.success()
        }

        val pollResult = container.statusRepository.pollFast(forceSlow = true)
        val observation = when (pollResult) {
            is RouterResult.Ok -> {
                val enrichedDevices = container.deviceRepository.enrichDevices(pollResult.data.devices)
                val state = pollResult.data.copy(devices = enrichedDevices)
                val snapshot = WidgetFormatter.buildSnapshot(
                    state = state,
                    dailyEntries = container.dailyUsageStore.history.value
                )
                container.widgetStore.save(snapshot)
                RouterWidgetUpdater.pushUpdate(applicationContext)

                val limitMb = state.monthlyUsage.limitMb
                val usedMb = state.monthlyUsage.usedMb
                val usedPercent = if (state.monthlyUsage.limitEnabled && limitMb != null && limitMb > 0.0 && usedMb != null) {
                    ((usedMb / limitMb) * 100.0).toInt().coerceAtLeast(0)
                } else {
                    null
                }
                val activeMacs = enrichedDevices
                    .filter { !it.isRouter && it.isOnline }
                    .map { it.mac }
                    .toSet()

                MonitorObservation.PollSuccess(
                    usageUsedPercent = usedPercent,
                    usageWarnPercent = state.monthlyUsage.warnPercentage,
                    cycleKey = computeCycleKey(state.monthlyUsage.cycleStartDay),
                    smsUnreadCount = container.statusRepository.smsUnreadCount.value,
                    activeDeviceMacs = activeMacs
                )
            }
            is RouterResult.NotLoggedIn -> null
            is RouterResult.Unreachable -> {
                container.widgetStore.markDisconnected()
                RouterWidgetUpdater.pushUpdate(applicationContext)
                MonitorObservation.PollFailure
            }
            else -> {
                MonitorObservation.PollFailure
            }
        }

        if (prefs.backgroundMonitorEnabled && !isImmediateRefresh && observation != null) {
            alertMutex.withLock {
                val prevState = container.monitorStateStore.read()
                val config = MonitorAlertConfig(
                    notifyQuotaWarning = prefs.notifyQuotaWarning,
                    notifyNewSms = prefs.notifyNewSms,
                    notifyNewDevice = prefs.notifyNewDevice,
                    notifyUnreachable = prefs.notifyUnreachable
                )
                val eval = MonitorAlertEvaluator.evaluate(prevState, config, observation)
                container.monitorStateStore.write(eval.nextState)
                RouterNotificationHelper.dispatchAlerts(
                    applicationContext,
                    eval.alerts,
                    routerName = (container.preferencesRepository.preferencesFlow.value.activeProfile?.operator
                        ?: RouterOperator.UNKNOWN).routerName
                )
            }
        }

        Result.success()
    }

    private fun computeCycleKey(cycleStartDay: Int?): String {
        val cal = Calendar.getInstance()
        val resetDay = (cycleStartDay ?: 1).coerceIn(1, 28)
        if (cal.get(Calendar.DAY_OF_MONTH) < resetDay) {
            cal.add(Calendar.MONTH, -1)
        }
        cal.set(Calendar.DAY_OF_MONTH, resetDay)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    companion object {
        const val KEY_IMMEDIATE_WIDGET_REFRESH = "immediate_widget_refresh"
        private val alertMutex = Mutex()
    }
}
