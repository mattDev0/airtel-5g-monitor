package dev.mattdev0.celldeck.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import dev.mattdev0.celldeck.domain.ConnectionStatus
import dev.mattdev0.celldeck.ui.devices.DevicesScreen
import dev.mattdev0.celldeck.ui.home.HomeScreen
import dev.mattdev0.celldeck.ui.onboarding.AddRouterModalSheet
import dev.mattdev0.celldeck.ui.onboarding.OnboardingScreen
import dev.mattdev0.celldeck.ui.signal.SignalScreen
import dev.mattdev0.celldeck.ui.tools.ToolsScreen
import dev.mattdev0.celldeck.ui.tools.ToolsSection

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SIGNAL("Signal", Icons.Rounded.SignalCellularAlt),
    DEVICES("Devices", Icons.Rounded.Devices),
    TOOLS("Tools", Icons.Rounded.Build),
}

@Composable
fun CellDeckApp(viewModel: CellDeckViewModel) {
    val repo = viewModel.repository
    val activeProfile by repo.activeProfile.collectAsState()
    val profiles by repo.profiles.collectAsState()
    val status by repo.connectionStatus.collectAsState()
    val statusMessage by repo.statusMessage.collectAsState()
    val mismatch by repo.mismatch.collectAsState()
    val capabilities by repo.capabilities.collectAsState()
    val dashboard by repo.dashboard.collectAsState()
    val signal by repo.signal.collectAsState()
    val devices by repo.devices.collectAsState()
    val wifi by repo.wifi.collectAsState()
    val sms by repo.sms.collectAsState()
    val diagnostics by repo.diagnostics.collectAsState()
    val bandLock by repo.bandLock.collectAsState()
    val cellLock by repo.cellLock.collectAsState()
    val banner by repo.actionBanner.collectAsState()

    val onboarding by viewModel.onboarding.collectAsState()
    val showAddSheet by viewModel.showAddRouterSheet.collectAsState()
    val busyAction by viewModel.busyAction.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    var currentTab by remember { mutableStateOf(AppTab.HOME) }
    var toolsSection by remember { mutableStateOf(ToolsSection.PING_TRACE) }

    LaunchedEffect(banner) {
        val msg = banner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            repo.clearBanner()
        }
    }

    if (activeProfile == null && status == ConnectionStatus.NEEDS_SETUP) {
        OnboardingScreen(
            state = onboarding,
            onHostChange = viewModel::updateOnboardingHost,
            onProbe = { viewModel.probeOnboardingHost() },
            onNameChange = viewModel::updateOnboardingName,
            onUsernameChange = viewModel::updateOnboardingUsername,
            onPasswordChange = viewModel::updateOnboardingPassword,
            onSave = viewModel::saveOnboardingRouter,
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = {
                            if (tab == AppTab.TOOLS && sms.unreadCount > 0) {
                                BadgedBox(badge = { Badge { Text("${sms.unreadCount}") } }) {
                                    Icon(tab.icon, contentDescription = tab.label)
                                }
                            } else {
                                Icon(tab.icon, contentDescription = tab.label)
                            }
                        },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (currentTab) {
                AppTab.HOME -> HomeScreen(
                    activeProfile = activeProfile,
                    profiles = profiles,
                    status = status,
                    statusMessage = statusMessage,
                    mismatch = mismatch,
                    capabilities = capabilities,
                    dashboard = dashboard,
                    wifiState = wifi,
                    diagnostics = diagnostics,
                    busyAction = busyAction,
                    onRefresh = viewModel::refreshNow,
                    onSelectProfile = viewModel::selectProfile,
                    onOpenAddRouter = { viewModel.openAddRouter() },
                    onAddDetectedRouter = { m -> viewModel.openAddRouter(prefillProbe = m.detectedProbe) },
                    onToggleMobileData = viewModel::toggleMobileData,
                    onSetNetworkMode = viewModel::setNetworkMode,
                    onLoadWifi = viewModel::refreshWifi,
                    onToggleWifiBand = { cfg, enabled ->
                        viewModel.saveWifi(cfg.copy(enabled = enabled))
                    },
                    onRunQuickPing = { host -> repo.startPing(host, count = 4) },
                    onStopPing = repo::stopDiagnostic,
                    onOpenFullPingTrace = {
                        toolsSection = ToolsSection.PING_TRACE
                        currentTab = AppTab.TOOLS
                    },
                    onOpenDevices = { currentTab = AppTab.DEVICES },
                    onOpenLocks = { currentTab = AppTab.SIGNAL },
                    onReboot = viewModel::rebootRouter,
                )

                AppTab.SIGNAL -> SignalScreen(
                    signal = signal,
                    routerModel = activeProfile?.model ?: dev.mattdev0.celldeck.model.RouterModel.GENERIC_ZLT,
                    capabilities = capabilities,
                    bandLock = bandLock,
                    cellLock = cellLock,
                    busyAction = busyAction,
                    onRefresh = viewModel::refreshSignal,
                    onSetNetworkMode = viewModel::setNetworkMode,
                    onSaveBandLock = viewModel::saveBandLock,
                    onSaveCellLock = viewModel::saveCellLock,
                )

                AppTab.DEVICES -> DevicesScreen(
                    devices = devices,
                    onRefresh = viewModel::refreshNow,
                )

                AppTab.TOOLS -> ToolsScreen(
                    initialSection = toolsSection,
                    activeProfile = activeProfile,
                    profiles = profiles,
                    dashboard = dashboard,
                    diagnostics = diagnostics,
                    sms = sms,
                    wifi = wifi,
                    busyAction = busyAction,
                    onStartPing = { host, count -> repo.startPing(host, count) },
                    onStartTrace = { host -> repo.startTraceroute(host) },
                    onStopDiag = repo::stopDiagnostic,
                    onClearDiag = repo::clearDiagnostic,
                    onRefreshSms = viewModel::refreshSms,
                    onMarkSmsRead = viewModel::markSmsRead,
                    onSendSms = viewModel::sendSms,
                    onDeleteSms = viewModel::deleteSms,
                    onRefreshWifi = viewModel::refreshWifi,
                    onSaveWifi = { cfg -> viewModel.saveWifi(cfg) },
                    onSelectProfile = viewModel::selectProfile,
                    onEditProfile = { profile -> viewModel.openAddRouter(editProfile = profile) },
                    onDeleteProfile = viewModel::deleteProfile,
                    onAddRouter = { viewModel.openAddRouter() },
                    onReboot = viewModel::rebootRouter,
                )
            }
        }
    }

    if (showAddSheet) {
        AddRouterModalSheet(
            state = onboarding,
            onDismiss = viewModel::closeAddRouter,
            onHostChange = viewModel::updateOnboardingHost,
            onProbe = { viewModel.probeOnboardingHost() },
            onNameChange = viewModel::updateOnboardingName,
            onUsernameChange = viewModel::updateOnboardingUsername,
            onPasswordChange = viewModel::updateOnboardingPassword,
            onSave = viewModel::saveOnboardingRouter,
        )
    }
}
