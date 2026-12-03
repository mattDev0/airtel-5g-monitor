@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.airtel.monitor.ui.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.airtel.monitor.R
import com.airtel.monitor.data.model.RouterFeatureFlags
import com.airtel.monitor.data.model.RouterModel
import com.airtel.monitor.data.model.WifiAdvancedBandConfig
import com.airtel.monitor.data.model.WifiPower411Config
import com.airtel.monitor.data.repository.WifiRepository.WifiBand
import com.airtel.monitor.ui.designsystem.ConfirmSheet
import com.airtel.monitor.ui.designsystem.ConfirmTier
import com.airtel.monitor.ui.designsystem.SectionCard
import com.airtel.monitor.ui.designsystem.SettingSwitchRow
import com.airtel.monitor.ui.designsystem.SettingValueRow
import com.airtel.monitor.ui.theme.AirtelTheme

@Composable
fun WifiAdvancedSheet(
    adv24g: WifiAdvancedBandConfig?,
    adv5g: WifiAdvancedBandConfig?,
    power411: WifiPower411Config?,
    featureFlags: RouterFeatureFlags,
    routerModel: RouterModel = RouterModel.UNKNOWN,
    isLoading: Boolean,
    isSaving: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onSaveBand: (WifiBand, WifiAdvancedBandConfig) -> Unit,
    onSavePower411: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val spacing = AirtelTheme.spacing
    val colors = AirtelTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    var selectedBandIdx by remember { mutableIntStateOf(0) }
    val activeBand = if (selectedBandIdx == 0) WifiBand.BAND_24G else WifiBand.BAND_5G
    val cfg = (if (activeBand == WifiBand.BAND_24G) adv24g else adv5g) ?: WifiAdvancedBandConfig()

    var channelInput by remember(activeBand, cfg.channel) { mutableStateOf(cfg.channel) }
    var bwInput by remember(activeBand, cfg.bandWidth) { mutableStateOf(cfg.bandWidth) }
    var txInput by remember(activeBand, cfg.txPower) { mutableStateOf(cfg.txPower) }
    var maxNumInput by remember(activeBand, cfg.maxNum) { mutableStateOf(cfg.maxNum.toString()) }
    var connectInput by remember(activeBand, cfg.connectNum) { mutableStateOf(cfg.connectNum.toString()) }
    var kickInput by remember(activeBand, cfg.eliminateNum) { mutableStateOf(cfg.eliminateNum.toString()) }
    var wmmInput by remember(activeBand, cfg.wifiWmm) { mutableStateOf(cfg.wifiWmm) }
    var perfInput by remember(activeBand, cfg.performance) { mutableStateOf(cfg.performance) }
    var dfsInput by remember(activeBand, cfg.dfsSwitch) { mutableStateOf(cfg.dfsSwitch) }
    var power411Input by remember(power411?.txPower24g) { mutableStateOf(power411?.txPower24g ?: "50") }
    var pendingSaveType by remember { mutableStateOf<Int?>(null) } // 1 = band adv, 2 = 411

    val maxNumParsed = maxNumInput.trim().toIntOrNull()
    val connParsed = connectInput.trim().toIntOrNull()
    val kickParsed = kickInput.trim().toIntOrNull()
    val validationErr = when {
        cfg.clientStaReadOnly -> null
        maxNumParsed == null || maxNumParsed !in 1..cfg.maxNumLimit ->
            "Max clients must be 1–${cfg.maxNumLimit}"
        connParsed == null || connParsed !in -99..0 ->
            "Connect RSSI must be -99 to 0"
        kickParsed == null || kickParsed !in -99..0 ->
            "Kickout RSSI must be -99 to 0"
        connParsed < kickParsed ->
            "Connect RSSI must be >= Kickout RSSI"
        else -> null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = AirtelTheme.shapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.xl, vertical = spacing.sm)
                .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            WifiSheetHeader(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.settings_wifi_advanced_title),
                subtitle = stringResource(R.string.settings_wifi_advanced_subtitle),
                isBusy = isLoading || isSaving,
                onRefresh = onRefresh
            )

            if (featureFlags.wifiPowerCmd411Available) {
                SectionCard(title = stringResource(R.string.settings_wifi_adv_tx_power)) {
                    val powerChoices = listOf(
                        "15" to stringResource(R.string.settings_wifi_power_short),
                        "50" to stringResource(R.string.settings_wifi_power_medium),
                        "100" to stringResource(R.string.settings_wifi_power_long)
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        powerChoices.forEachIndexed { idx, (code, label) ->
                            SegmentedButton(
                                selected = power411Input == code,
                                enabled = !isSaving,
                                onClick = { power411Input = code },
                                shape = SegmentedButtonDefaults.itemShape(idx, powerChoices.size)
                            ) {
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Button(
                        onClick = { pendingSaveType = 2 },
                        enabled = !isSaving && !isLoading,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.action_save))
                    }
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf(WifiBand.BAND_24G, WifiBand.BAND_5G).forEachIndexed { idx, band ->
                    SegmentedButton(
                        selected = selectedBandIdx == idx,
                        onClick = { selectedBandIdx = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, 2)
                    ) {
                        Text(band.label)
                    }
                }
            }

            if (cfg.clientStaReadOnly) {
                SectionCard {
                    Text(
                        text = stringResource(R.string.settings_wifi_adv_sta_readonly),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.warning
                    )
                }
            }

            SectionCard {
                SettingValueRow(
                    label = "Country / Standard",
                    value = listOfNotNull(
                        cfg.countryCode.takeIf { it.isNotBlank() },
                        wifiWorkModeLabel(activeBand, cfg.wifiWorkMode, routerModel)
                    ).joinToString(" · ").ifBlank { "--" }
                )

                Text(
                    text = stringResource(R.string.settings_wifi_adv_bandwidth),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val bwOptions = if (activeBand == WifiBand.BAND_24G) {
                    listOf("0" to "20 MHz", "1" to "40 MHz", "2" to "20/40 MHz")
                } else {
                    buildList {
                        add("0" to "20 MHz")
                        add("1" to "40 MHz")
                        add("3" to "80 MHz")
                        if (dfsInput && routerModel.supports160Mhz5g) add("4" to "160 MHz")
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    bwOptions.forEach { (code, label) ->
                        FilterChip(
                            selected = bwInput == code,
                            enabled = !cfg.clientStaReadOnly && !isSaving,
                            onClick = { bwInput = code },
                            label = { Text(label) }
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_wifi_adv_channel),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val baseChannels = if (activeBand == WifiBand.BAND_24G) {
                    listOf("auto", "1", "6", "11")
                } else {
                    listOf("auto", "36", "40", "44", "48", "149", "153", "157", "161")
                }
                val channelChoices = remember(baseChannels, cfg.channel) {
                    if (cfg.channel.isNotBlank() && cfg.channel !in baseChannels) {
                        listOf(cfg.channel) + baseChannels
                    } else {
                        baseChannels
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    channelChoices.forEach { ch ->
                        FilterChip(
                            selected = channelInput.equals(ch, ignoreCase = true),
                            enabled = !cfg.clientStaReadOnly && !isSaving,
                            onClick = { channelInput = ch },
                            label = { Text(if (ch.equals("auto", true)) "Auto" else "Ch $ch") }
                        )
                    }
                }

                if (!featureFlags.wifiPowerCmd411Available) {
                    Text(
                        text = stringResource(R.string.settings_wifi_adv_tx_power),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val txChoices = remember(cfg.txPower) {
                        val std = listOf("25", "50", "75", "100")
                        if (cfg.txPower.isNotBlank() && cfg.txPower !in std) std + cfg.txPower else std
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs)
                    ) {
                        txChoices.forEach { p ->
                            FilterChip(
                                selected = txInput == p,
                                enabled = !cfg.clientStaReadOnly && !isSaving,
                                onClick = { txInput = p },
                                label = { Text("$p%") }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = maxNumInput,
                    onValueChange = { maxNumInput = it },
                    label = { Text("${stringResource(R.string.settings_wifi_adv_max_clients)} (1–${cfg.maxNumLimit})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !cfg.clientStaReadOnly && !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm)
                ) {
                    OutlinedTextField(
                        value = connectInput,
                        onValueChange = { connectInput = it },
                        label = { Text(stringResource(R.string.settings_wifi_adv_connect_rssi)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        singleLine = true,
                        enabled = !cfg.clientStaReadOnly && !isSaving,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = kickInput,
                        onValueChange = { kickInput = it },
                        label = { Text(stringResource(R.string.settings_wifi_adv_kick_rssi)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        singleLine = true,
                        enabled = !cfg.clientStaReadOnly && !isSaving,
                        modifier = Modifier.weight(1f)
                    )
                }

                SettingSwitchRow(
                    title = stringResource(R.string.settings_wifi_adv_wmm),
                    checked = wmmInput,
                    enabled = !cfg.clientStaReadOnly && !isSaving,
                    onCheckedChange = { wmmInput = it }
                )
                SettingSwitchRow(
                    title = stringResource(R.string.settings_wifi_adv_perf),
                    checked = perfInput,
                    enabled = !cfg.clientStaReadOnly && !isSaving,
                    onCheckedChange = { perfInput = it }
                )
                if (activeBand == WifiBand.BAND_5G) {
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_wifi_adv_dfs),
                        subtitle = stringResource(R.string.settings_wifi_adv_dfs_desc),
                        checked = dfsInput,
                        enabled = !cfg.clientStaReadOnly && !isSaving,
                        onCheckedChange = { enabled ->
                            dfsInput = enabled
                            if (!enabled && bwInput == "4") bwInput = "3"
                        }
                    )
                }
            }

            val shownErr = validationErr ?: errorMessage
            if (!shownErr.isNullOrBlank()) {
                Text(shownErr, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }

            SheetActionRow(
                canSave = !cfg.clientStaReadOnly && validationErr == null && !isSaving && !isLoading,
                onDismiss = onDismiss,
                onSave = { pendingSaveType = 1 }
            )
        }
    }

    pendingSaveType?.let { saveType ->
        ConfirmSheet(
            title = stringResource(R.string.settings_wifi_adv_confirm_title),
            impactMessage = stringResource(R.string.settings_wifi_adv_confirm_impact),
            confirmLabel = stringResource(R.string.action_save),
            tier = ConfirmTier.CONNECTIVITY,
            onConfirm = {
                pendingSaveType = null
                if (saveType == 2) {
                    onSavePower411(power411Input)
                } else {
                    onSaveBand(
                        activeBand,
                        cfg.copy(
                            txPower = txInput,
                            channel = channelInput,
                            bandWidth = bwInput,
                            maxNum = maxNumParsed ?: cfg.maxNum,
                            connectNum = connParsed ?: cfg.connectNum,
                            eliminateNum = kickParsed ?: cfg.eliminateNum,
                            wifiWmm = wmmInput,
                            performance = perfInput,
                            dfsSwitch = dfsInput
                        )
                    )
                }
            },
            onDismiss = { pendingSaveType = null }
        )
    }
}

internal fun wifiWorkModeLabel(
    band: WifiBand,
    raw: String,
    model: RouterModel = RouterModel.UNKNOWN
): String? {
    val clean = raw.trim()
    if (clean.isEmpty()) return null
    if (clean.contains("802.11", ignoreCase = true)) return clean
    if (model == RouterModel.X17U) {
        return if (band == WifiBand.BAND_24G) {
            when (clean) {
                "0" -> "802.11b/g"
                "1" -> "802.11b"
                "4" -> "802.11g"
                "6" -> "802.11b/g/n"
                "9" -> "802.11b/g/n"
                "16" -> "802.11g/n/ax"
                else -> "Standard $clean"
            }
        } else {
            when (clean) {
                "2" -> "802.11a"
                "8" -> "802.11a/n"
                "14" -> "802.11a/n/ac"
                "15" -> "802.11n/ac"
                "17" -> "802.11n/ac/ax"
                "18" -> "802.11a/n/ac/ax"
                else -> "Standard $clean"
            }
        }
    }
    return if (band == WifiBand.BAND_24G) {
        when (clean) {
            "0" -> "802.11b/g"
            "1" -> "802.11b"
            "4" -> "802.11g"
            "6" -> "802.11n"
            "9" -> "802.11b/g/n"
            "16" -> "802.11b/g/n/ax"
            else -> "Standard $clean"
        }
    } else {
        when (clean) {
            "2" -> "802.11a"
            "8" -> "802.11a/n"
            "14" -> "802.11a/n/ac"
            "15" -> "802.11n/ac"
            "17" -> "802.11a/n/ac/ax"
            "18" -> "802.11a/n/ac/ax"
            else -> "Standard $clean"
        }
    }
}

@Composable
private fun WifiSheetHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isBusy: Boolean,
    onRefresh: () -> Unit
) {
    val spacing = AirtelTheme.spacing
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = AirtelTheme.shapes.tile,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(44.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(10.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onRefresh, enabled = !isBusy) {
            if (isBusy) {
                LoadingIndicator(modifier = Modifier.size(20.dp))
            } else {
                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cd_refresh_settings))
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val spacing = AirtelTheme.spacing
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm)
    ) {
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.weight(1f)
        ) {
            Text(stringResource(R.string.action_cancel))
        }
        Button(
            onClick = onSave,
            enabled = canSave,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.weight(1f)
        ) {
            Text(stringResource(R.string.action_save))
        }
    }
}
