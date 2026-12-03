@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.airtel.monitor.ui.feature.settings

import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import com.airtel.monitor.data.model.RouterProfile
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.airtel.monitor.R
import com.airtel.monitor.core.datastore.SpeedUnitPreference
import com.airtel.monitor.core.datastore.ThemePreference
import com.airtel.monitor.core.notifications.RouterNotificationHelper
import com.airtel.monitor.core.util.NetworkFormatters
import com.airtel.monitor.data.model.WifiBandDetail
import com.airtel.monitor.data.repository.WifiRepository.WifiBand
import com.airtel.monitor.ui.components.SettingsDialog
import com.airtel.monitor.ui.designsystem.ConfirmSheet
import com.airtel.monitor.ui.designsystem.ConfirmTier
import com.airtel.monitor.ui.designsystem.SectionCard
import com.airtel.monitor.ui.designsystem.SettingRow
import com.airtel.monitor.ui.designsystem.SettingSwitchRow
import com.airtel.monitor.ui.designsystem.SettingValueRow
import com.airtel.monitor.ui.theme.AirtelTheme
import com.airtel.monitor.work.RouterMonitorScheduler

private enum class PendingConnectivityConfirm {
    ROAMING_ON,
    ROAMING_OFF,
    LTE_CA_ON,
    LTE_CA_OFF,
    NR_CA_ON,
    NR_CA_OFF
}

@Composable
fun SettingsHubScreen(
    viewModel: SettingsHubViewModel,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onOpenMessages: () -> Unit = {},
    onOpenSystemTools: () -> Unit = {},
    onOpenSetupWizard: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val spacing = AirtelTheme.spacing
    val colors = AirtelTheme.colors
    val context = LocalContext.current
    val resources = LocalResources.current

    var pendingConfirm by remember { mutableStateOf<PendingConnectivityConfirm?>(null) }
    var routerToRemove by remember { mutableStateOf<RouterProfile?>(null) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            viewModel.emitFeedback(resources.getString(R.string.settings_notif_permission_denied))
        }
        viewModel.setBackgroundMonitoring(true)
        RouterMonitorScheduler.syncPeriodicMonitor(context, enabled = true)
    }

    val copyToClipboard: (String, String) -> Unit = { label, value ->
        if (value.isNotBlank()) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(label, value))
            viewModel.emitFeedback(resources.getString(R.string.copied_to_clipboard_fmt, label))
        }
    }

    LaunchedEffect(uiState.activeRouterId) {
        viewModel.ensureLoadedOnOpen()
    }

    val isRefreshingAny = uiState.wifiRadioLoading || uiState.lanLoading
    val wifi24 = uiState.wifiBandDetails.band24g
    val wifi5 = uiState.wifiBandDetails.band5g

    routerToRemove?.let { router ->
        AlertDialog(
            onDismissRequest = { routerToRemove = null },
            title = { Text(stringResource(R.string.settings_routers_remove_title, router.label)) },
            text = { Text(stringResource(R.string.settings_routers_remove_body, router.host)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeRouter(router.id)
                    routerToRemove = null
                }) { Text(stringResource(R.string.settings_routers_remove_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { routerToRemove = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        item(key = "section_wifi") {
            SectionCard(
                title = stringResource(R.string.settings_wifi_section_title),
                subtitle = stringResource(R.string.settings_wifi_section_subtitle),
                trailing = {
                    IconButton(
                        onClick = viewModel::loadWifiRadios,
                        enabled = !isRefreshingAny && !uiState.wifiRadioSaving,
                        modifier = Modifier.size(36.dp)
                    ) {
                        if (uiState.wifiRadioLoading) {
                            LoadingIndicator(modifier = Modifier.size(20.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            ) {
                SettingRow(
                    title = stringResource(R.string.settings_wifi_edit_24g),
                    subtitle = bandSummaryText(wifi24, stringResource(R.string.settings_wifi_band_off)),
                    leadingIcon = Icons.Rounded.Tune,
                    enabled = !uiState.wifiRadioSaving,
                    onClick = { viewModel.openSheet(ActiveSettingsSheet.EDIT_WIFI_24G) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingRow(
                    title = stringResource(R.string.settings_wifi_edit_5g),
                    subtitle = bandSummaryText(wifi5, stringResource(R.string.settings_wifi_band_off)),
                    leadingIcon = Icons.Rounded.Tune,
                    enabled = !uiState.wifiRadioSaving,
                    onClick = { viewModel.openSheet(ActiveSettingsSheet.EDIT_WIFI_5G) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingRow(
                    title = stringResource(R.string.settings_wifi_share_qr),
                    subtitle = stringResource(R.string.settings_wifi_share_qr_subtitle),
                    leadingIcon = Icons.Rounded.QrCode2,
                    onClick = { viewModel.openSheet(ActiveSettingsSheet.WIFI_QR) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingRow(
                    title = stringResource(R.string.settings_wifi_advanced_title),
                    subtitle = stringResource(R.string.settings_wifi_advanced_subtitle),
                    leadingIcon = Icons.Rounded.Tune,
                    enabled = !uiState.wifiRadioSaving,
                    onClick = { viewModel.openSheet(ActiveSettingsSheet.WIFI_ADVANCED) }
                )

                if (!uiState.wifiRadioMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.wifiRadioMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.wifiRadioIsError) colors.error else colors.success,
                        modifier = Modifier.padding(top = spacing.xs)
                    )
                }
            }
        }

        item(key = "section_mobile") {
            SectionCard(
                title = stringResource(R.string.settings_mobile_section_title),
                subtitle = stringResource(R.string.settings_mobile_section_subtitle),
                trailing = {
                    IconButton(
                        onClick = viewModel::loadMobileAdvanced,
                        enabled = !uiState.mobileAdvancedLoading && !uiState.mobileSaving,
                        modifier = Modifier.size(36.dp)
                    ) {
                        if (uiState.mobileAdvancedLoading) {
                            LoadingIndicator(modifier = Modifier.size(20.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            ) {
                if (uiState.featureFlags.networkSetAvailable) {
                    SettingRow(
                        title = stringResource(R.string.settings_mobile_mode_label),
                        subtitle = if (uiState.mobileAdvanced.plmnLocked) {
                            stringResource(R.string.settings_mobile_plmn_locked_note)
                        } else {
                            uiState.networkModeSummary
                        },
                        trailingValue = uiState.networkModeLabel,
                        leadingIcon = Icons.Rounded.Tune,
                        enabled = !uiState.mobileSaving,
                        onClick = { viewModel.openSheet(ActiveSettingsSheet.MOBILE_NETWORK_MODE) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
                SettingSwitchRow(
                    title = stringResource(R.string.settings_mobile_roaming_toggle),
                    subtitle = stringResource(R.string.settings_mobile_roaming_desc),
                    checked = uiState.roamingEnabled,
                    enabled = !uiState.mobileSaving,
                    onCheckedChange = { enable ->
                        pendingConfirm = if (enable) {
                            PendingConnectivityConfirm.ROAMING_ON
                        } else {
                            PendingConnectivityConfirm.ROAMING_OFF
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_mobile_lte_ca_toggle),
                    subtitle = stringResource(R.string.settings_mobile_lte_ca_desc),
                    checked = uiState.lteCaEnabled,
                    enabled = !uiState.mobileSaving,
                    onCheckedChange = { enable ->
                        pendingConfirm = if (enable) {
                            PendingConnectivityConfirm.LTE_CA_ON
                        } else {
                            PendingConnectivityConfirm.LTE_CA_OFF
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_mobile_nr_ca_toggle),
                    subtitle = stringResource(R.string.settings_mobile_nr_ca_desc),
                    checked = uiState.nrCaEnabled,
                    enabled = !uiState.mobileSaving,
                    onCheckedChange = { enable ->
                        pendingConfirm = if (enable) {
                            PendingConnectivityConfirm.NR_CA_ON
                        } else {
                            PendingConnectivityConfirm.NR_CA_OFF
                        }
                    }
                )

                if (!uiState.mobileMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.mobileMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.mobileIsError) colors.error else colors.success,
                        modifier = Modifier.padding(top = spacing.xs)
                    )
                }
            }
        }

        item(key = "section_lan_dhcp") {
            val lan = uiState.lanConfig
            SectionCard(
                title = stringResource(R.string.settings_lan_section_title),
                subtitle = stringResource(R.string.settings_lan_section_subtitle),
                trailing = {
                    IconButton(
                        onClick = viewModel::loadDns,
                        enabled = !uiState.lanLoading && !uiState.lanSaving,
                        modifier = Modifier.size(36.dp)
                    ) {
                        if (uiState.lanLoading) {
                            LoadingIndicator(modifier = Modifier.size(20.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            ) {
                SettingValueRow(
                    label = stringResource(R.string.settings_lan_gateway_label),
                    value = "${lan.lanIp} / ${lan.netMask}"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingValueRow(
                    label = stringResource(R.string.settings_lan_dhcp_label),
                    value = if (!uiState.lanLoaded) {
                        "--"
                    } else if (lan.dhcpEnabled) {
                        val lease = lan.expireTime.ifBlank { "24h" }
                        "${lan.ipBegin} – ${lan.ipEnd} · $lease"
                    } else {
                        stringResource(R.string.settings_lan_dhcp_off)
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingValueRow(
                    label = stringResource(R.string.settings_lan_dns_label),
                    value = when {
                        !uiState.lanLoaded -> "--"
                        lan.primaryDns.isBlank() && lan.secondaryDns.isBlank() -> stringResource(R.string.settings_lan_dns_auto)
                        lan.secondaryDns.isBlank() -> lan.primaryDns
                        else -> "${lan.primaryDns} · ${lan.secondaryDns}"
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingRow(
                    title = stringResource(R.string.settings_lan_edit_btn),
                    leadingIcon = Icons.Rounded.Dns,
                    enabled = !uiState.lanSaving,
                    onClick = { viewModel.openSheet(ActiveSettingsSheet.LAN_DHCP) }
                )

                if (!uiState.lanMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.lanMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.lanIsError) colors.error else colors.success,
                        modifier = Modifier.padding(top = spacing.xs)
                    )
                }
            }
        }

        item(key = "section_more") {
            SectionCard(title = stringResource(R.string.settings_more_title)) {
                SettingRow(
                    title = stringResource(R.string.settings_messages_shortcut_title),
                    subtitle = stringResource(R.string.settings_messages_shortcut_subtitle),
                    leadingIcon = Icons.Rounded.MailOutline,
                    onClick = onOpenMessages
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingRow(
                    title = stringResource(R.string.settings_system_shortcut_title),
                    subtitle = stringResource(R.string.settings_system_shortcut_subtitle),
                    leadingIcon = Icons.Rounded.Tune,
                    onClick = onOpenSystemTools
                )
            }
        }

        item(key = "section_routers") {
            SectionCard(
                title = stringResource(R.string.settings_routers_title),
                subtitle = stringResource(R.string.settings_routers_subtitle)
            ) {
                uiState.routers.forEach { router ->
                    val isActive = router.id == uiState.activeRouterId
                    SettingRow(
                        title = router.label,
                        subtitle = if (isActive) {
                            stringResource(R.string.settings_routers_active_fmt, router.host)
                        } else {
                            stringResource(R.string.settings_routers_inactive_fmt, router.host)
                        },
                        leadingIcon = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.Router,
                        enabled = !isActive,
                        onClick = { routerToRemove = router }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
                SettingRow(
                    title = stringResource(R.string.settings_routers_add),
                    subtitle = stringResource(R.string.settings_routers_add_subtitle),
                    leadingIcon = Icons.Rounded.Add,
                    onClick = onOpenSetupWizard
                )
            }
        }

        item(key = "section_app_prefs") {
            SectionCard(
                title = stringResource(R.string.settings_connection_title),
                subtitle = stringResource(
                    R.string.settings_connection_subtitle,
                    uiState.routerHost,
                    uiState.username
                )
            ) {
                SettingRow(
                    title = stringResource(R.string.settings_edit_connection),
                    trailingValue = stringResource(
                        R.string.settings_poll_rate_fmt,
                        NetworkFormatters.formatPollInterval(uiState.pollIntervalSeconds)
                    ),
                    leadingIcon = Icons.Rounded.Router,
                    onClick = viewModel::openConnectionDialog
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_mask_sensitive_title),
                    subtitle = stringResource(R.string.settings_mask_sensitive_desc),
                    checked = uiState.maskSensitive,
                    onCheckedChange = viewModel::setMaskSensitive
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                    modifier = Modifier.padding(top = spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.settings_theme_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val options = ThemePreference.entries
                        options.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = uiState.themePreference == option,
                                onClick = { viewModel.setThemePreference(option) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size)
                            ) {
                                Text(
                                    text = when (option) {
                                        ThemePreference.SYSTEM -> stringResource(R.string.settings_theme_system)
                                        ThemePreference.LIGHT -> stringResource(R.string.settings_theme_light)
                                        ThemePreference.DARK -> stringResource(R.string.settings_theme_dark)
                                    }
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_speed_unit_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val units = SpeedUnitPreference.entries
                        units.forEachIndexed { index, unit ->
                            SegmentedButton(
                                selected = uiState.speedUnitPreference == unit,
                                onClick = { viewModel.setSpeedUnitPreference(unit) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = units.size)
                            ) {
                                Text(
                                    text = when (unit) {
                                        SpeedUnitPreference.MBPS -> stringResource(R.string.settings_unit_mbps)
                                        SpeedUnitPreference.MBS -> stringResource(R.string.settings_unit_mbs)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "section_notifications") {
            SectionCard(
                title = stringResource(R.string.settings_notifications_title),
                subtitle = stringResource(R.string.settings_notifications_subtitle)
            ) {
                SettingSwitchRow(
                    title = stringResource(R.string.settings_bg_monitor_enable),
                    subtitle = stringResource(R.string.settings_bg_monitor_desc),
                    checked = uiState.backgroundMonitorEnabled,
                    leadingIcon = Icons.Rounded.Notifications,
                    onCheckedChange = { enable ->
                        if (enable) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !RouterNotificationHelper.hasNotificationPermission(context)
                            ) {
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                viewModel.setBackgroundMonitoring(true)
                                RouterMonitorScheduler.syncPeriodicMonitor(context, enabled = true)
                            }
                        } else {
                            viewModel.setBackgroundMonitoring(false)
                            RouterMonitorScheduler.syncPeriodicMonitor(context, enabled = false)
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_notify_quota),
                    subtitle = stringResource(R.string.settings_notify_quota_desc),
                    checked = uiState.notifyQuotaWarning,
                    enabled = uiState.backgroundMonitorEnabled,
                    onCheckedChange = viewModel::setNotifyQuotaWarning
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_notify_sms),
                    subtitle = stringResource(R.string.settings_notify_sms_desc),
                    checked = uiState.notifyNewSms,
                    enabled = uiState.backgroundMonitorEnabled,
                    onCheckedChange = viewModel::setNotifyNewSms
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_notify_device),
                    subtitle = stringResource(R.string.settings_notify_device_desc),
                    checked = uiState.notifyNewDevice,
                    enabled = uiState.backgroundMonitorEnabled,
                    onCheckedChange = viewModel::setNotifyNewDevice
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingSwitchRow(
                    title = stringResource(R.string.settings_notify_unreachable),
                    subtitle = stringResource(R.string.settings_notify_unreachable_desc),
                    checked = uiState.notifyUnreachable,
                    enabled = uiState.backgroundMonitorEnabled,
                    onCheckedChange = viewModel::setNotifyUnreachable
                )
            }
        }

        item(key = "section_about_setup") {
            val appVersion = remember(context) {
                runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty().ifBlank { "3.3.0" }
            }
            SectionCard(title = stringResource(R.string.settings_about_app_title)) {
                SettingRow(
                    title = stringResource(R.string.settings_setup_wizard_title),
                    subtitle = stringResource(R.string.settings_setup_wizard_subtitle),
                    leadingIcon = Icons.Rounded.Router,
                    onClick = onOpenSetupWizard
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                SettingValueRow(
                    label = stringResource(R.string.settings_app_version_label),
                    value = appVersion
                )
                Text(
                    text = stringResource(R.string.settings_licenses_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = spacing.xs)
                )
            }
        }
    }

    if (uiState.showConnectionDialog) {
        SettingsDialog(
            currentHost = uiState.routerHost,
            currentUser = uiState.username,
            currentPassword = viewModel.storedPassword(),
            currentPollInterval = uiState.pollIntervalSeconds,
            onDismiss = viewModel::dismissConnectionDialog,
            onSave = viewModel::saveConnectionSettings
        )
    }

    when (uiState.activeSheet) {
        ActiveSettingsSheet.EDIT_WIFI_24G -> {
            WifiBandEditorSheet(
                band = WifiBand.BAND_24G,
                initialDetail = uiState.wifiBandDetails.band24g,
                hasWifiSamesSupported = uiState.wifiBandDetails.hasWifiSames,
                initialWifiSames = uiState.wifiBandDetails.wifiSames,
                isLoading = uiState.wifiRadioLoading,
                isSaving = uiState.wifiRadioSaving,
                errorMessage = uiState.wifiRadioMessage?.takeIf { uiState.wifiRadioIsError },
                onDismiss = viewModel::dismissSheet,
                onSave = { ssid, key, auth, visible, sames, syncBoth ->
                    viewModel.saveWifiBandConfig(
                        band = WifiBand.BAND_24G,
                        ssid = ssid,
                        key = key,
                        authenticationType = auth,
                        visibleBroadcast = visible,
                        wifiSames = sames,
                        applySameToBothBands = syncBoth
                    )
                }
            )
        }
        ActiveSettingsSheet.EDIT_WIFI_5G -> {
            WifiBandEditorSheet(
                band = WifiBand.BAND_5G,
                initialDetail = uiState.wifiBandDetails.band5g,
                hasWifiSamesSupported = uiState.wifiBandDetails.hasWifiSames,
                initialWifiSames = uiState.wifiBandDetails.wifiSames,
                isLoading = uiState.wifiRadioLoading,
                isSaving = uiState.wifiRadioSaving,
                errorMessage = uiState.wifiRadioMessage?.takeIf { uiState.wifiRadioIsError },
                onDismiss = viewModel::dismissSheet,
                onSave = { ssid, key, auth, visible, sames, syncBoth ->
                    viewModel.saveWifiBandConfig(
                        band = WifiBand.BAND_5G,
                        ssid = ssid,
                        key = key,
                        authenticationType = auth,
                        visibleBroadcast = visible,
                        wifiSames = sames,
                        applySameToBothBands = syncBoth
                    )
                }
            )
        }
        ActiveSettingsSheet.WIFI_QR -> {
            WifiQrSheet(
                bandDetails = uiState.wifiBandDetails,
                isLoading = uiState.wifiRadioLoading,
                maskSensitive = uiState.maskSensitive,
                onCopyPassword = copyToClipboard,
                onDismiss = viewModel::dismissSheet
            )
        }
        ActiveSettingsSheet.WIFI_ADVANCED -> {
            WifiAdvancedSheet(
                adv24g = uiState.wifiAdv24g,
                adv5g = uiState.wifiAdv5g,
                power411 = uiState.wifiPower411,
                featureFlags = uiState.featureFlags,
                routerModel = uiState.routerModel,
                isLoading = uiState.wifiRadioLoading,
                isSaving = uiState.wifiRadioSaving,
                errorMessage = uiState.wifiRadioMessage?.takeIf { uiState.wifiRadioIsError },
                onRefresh = viewModel::loadWifiAdvanced,
                onSaveBand = viewModel::saveWifiAdvanced,
                onSavePower411 = viewModel::saveWifiPower411,
                onDismiss = viewModel::dismissSheet
            )
        }
        ActiveSettingsSheet.MOBILE_NETWORK_MODE -> {
            NetworkModeSheet(
                config = uiState.mobileAdvanced,
                isLoading = uiState.mobileAdvancedLoading,
                isSaving = uiState.mobileSaving,
                statusMessage = uiState.mobileMessage,
                statusIsError = uiState.mobileIsError,
                onDismiss = viewModel::dismissSheet,
                onSelectMode = viewModel::setNetworkMode
            )
        }
        ActiveSettingsSheet.LAN_DHCP -> {
            LanDhcpEditorSheet(
                currentHost = uiState.routerHost,
                initialConfig = uiState.lanConfig,
                isLoading = uiState.lanLoading,
                isSaving = uiState.lanSaving,
                errorMessage = uiState.lanMessage?.takeIf { uiState.lanIsError },
                onDismiss = viewModel::dismissSheet,
                onSave = viewModel::saveLanDhcpSettings
            )
        }
        null -> Unit
    }

    pendingConfirm?.let { action ->
        val (title, impact, confirmLabel) = when (action) {
            PendingConnectivityConfirm.ROAMING_ON -> Triple(
                "Enable data roaming?",
                "Cellular data may connect over roaming partner networks and incur roaming charges.",
                stringResource(R.string.confirm_enable)
            )
            PendingConnectivityConfirm.ROAMING_OFF -> Triple(
                "Turn off data roaming?",
                "Cellular data drops if the SIM falls back to a roaming network.",
                stringResource(R.string.confirm_turn_off)
            )
            PendingConnectivityConfirm.LTE_CA_ON -> Triple(
                "Enable LTE carrier aggregation?",
                "Modem reconfigures 4G carrier aggregation, briefly interrupting cellular data.",
                stringResource(R.string.confirm_enable)
            )
            PendingConnectivityConfirm.LTE_CA_OFF -> Triple(
                "Turn off LTE carrier aggregation?",
                "Modem reconfigures 4G radio channels and peak 4G throughput may decrease.",
                stringResource(R.string.confirm_turn_off)
            )
            PendingConnectivityConfirm.NR_CA_ON -> Triple(
                "Enable 5G NR carrier aggregation?",
                "Modem reconfigures 5G carrier aggregation, briefly interrupting cellular data.",
                stringResource(R.string.confirm_enable)
            )
            PendingConnectivityConfirm.NR_CA_OFF -> Triple(
                "Turn off 5G NR carrier aggregation?",
                "Modem reconfigures 5G channels and peak 5G throughput may decrease.",
                stringResource(R.string.confirm_turn_off)
            )
        }
        ConfirmSheet(
            title = title,
            impactMessage = impact,
            confirmLabel = confirmLabel,
            tier = ConfirmTier.CONNECTIVITY,
            onDismiss = { pendingConfirm = null },
            onConfirm = {
                val target = action
                pendingConfirm = null
                when (target) {
                    PendingConnectivityConfirm.ROAMING_ON -> viewModel.setDataRoaming(true)
                    PendingConnectivityConfirm.ROAMING_OFF -> viewModel.setDataRoaming(false)
                    PendingConnectivityConfirm.LTE_CA_ON -> viewModel.setCarrierAggregation(lteCa = true)
                    PendingConnectivityConfirm.LTE_CA_OFF -> viewModel.setCarrierAggregation(lteCa = false)
                    PendingConnectivityConfirm.NR_CA_ON -> viewModel.setCarrierAggregation(nrCa = true)
                    PendingConnectivityConfirm.NR_CA_OFF -> viewModel.setCarrierAggregation(nrCa = false)
                }
            }
        )
    }
}

@Composable
private fun bandSummaryText(detail: WifiBandDetail, offLabel: String): String {
    if (!detail.enabled) return offLabel
    val ssid = detail.ssid.ifBlank { "--" }
    return stringResource(
        R.string.settings_wifi_band_summary_fmt,
        ssid,
        detail.channel.ifBlank { "Auto" },
        detail.securityLabel
    )
}
