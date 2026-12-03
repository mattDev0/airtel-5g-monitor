package dev.mattdev0.celldeck.ui.signal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mattdev0.celldeck.model.BandLockState
import dev.mattdev0.celldeck.model.CellLockEntry
import dev.mattdev0.celldeck.model.CellLockState
import dev.mattdev0.celldeck.model.RadioMetrics
import dev.mattdev0.celldeck.model.RouterCapabilities
import dev.mattdev0.celldeck.model.RouterModel
import dev.mattdev0.celldeck.model.SignalState
import dev.mattdev0.celldeck.ui.components.DeckCard
import dev.mattdev0.celldeck.ui.components.MetricKeyValue
import dev.mattdev0.celldeck.ui.components.NetworkModePickerSheet
import dev.mattdev0.celldeck.ui.components.PillBadge
import dev.mattdev0.celldeck.ui.components.rsrpColor
import dev.mattdev0.celldeck.ui.components.sinrColor
import dev.mattdev0.celldeck.ui.theme.TabularNumeralStyle

@Composable
fun SignalScreen(
    signal: SignalState,
    routerModel: RouterModel,
    capabilities: RouterCapabilities,
    bandLock: BandLockState?,
    cellLock: CellLockState?,
    busyAction: Boolean,
    onRefresh: () -> Unit,
    onSetNetworkMode: (String) -> Unit,
    onSaveBandLock: (BandLockState) -> Unit,
    onSaveCellLock: (isNr: Boolean, enabled: Boolean, entries: List<CellLockEntry>) -> Unit,
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }
    var showModeSheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Radio & Signal", style = MaterialTheme.typography.titleLarge)
                val sub = listOfNotNull(
                    signal.networkType.takeIf { it.isNotBlank() },
                    signal.operatorName.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh signal")
            }
        }

        DeckCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Network Mode", style = MaterialTheme.typography.titleMedium)
                    Text(
                        signal.networkModeLabel.ifBlank { "Automatic" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                androidx.compose.material3.FilledTonalButton(
                    onClick = { showModeSheet = true },
                    enabled = !busyAction,
                ) {
                    Text("Change")
                }
            }
        }

        if (signal.nr.hasData) {
            RadioBandCard(title = "5G NR", radio = signal.nr)
        }
        if (signal.lte.hasData) {
            RadioBandCard(title = "4G LTE Anchor", radio = signal.lte)
        }
        if (!signal.nr.hasData && !signal.lte.hasData) {
            DeckCard {
                Text(
                    "No cellular RF telemetry available yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (signal.neighbours.isNotEmpty()) {
            DeckCard {
                Text("Neighbour Cells (${signal.neighbours.size})", style = MaterialTheme.typography.titleMedium)
                signal.neighbours.forEachIndexed { idx, cell ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("${cell.rat} · PCI ${cell.pci.ifBlank { "—" }}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Freq ${cell.frequency.ifBlank { "—" }}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = cell.rsrpDbm?.let { "$it dBm" } ?: "—",
                            style = MaterialTheme.typography.titleMedium.merge(TabularNumeralStyle),
                            color = rsrpColor(cell.rsrpDbm),
                        )
                    }
                }
            }
        }

        if (capabilities.bandLockSupported && bandLock != null && !bandLock.restricted) {
            BandLockEditorCard(
                state = bandLock,
                busy = busyAction,
                onSave = onSaveBandLock,
            )
        }

        if (capabilities.cellLockSupported && cellLock != null && !cellLock.restricted) {
            CellLockEditorCard(
                state = cellLock,
                busy = busyAction,
                onSave = onSaveCellLock,
            )
        }
    }

    if (showModeSheet) {
        NetworkModePickerSheet(
            model = routerModel,
            currentModeCode = signal.networkModeCode,
            busy = busyAction,
            onSelectMode = onSetNetworkMode,
            onDismiss = { showModeSheet = false },
        )
    }
}

@Composable
private fun RadioBandCard(
    title: String,
    radio: RadioMetrics,
) {
    DeckCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (radio.band.isNotBlank()) {
                    PillBadge(
                        text = radio.band,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (radio.bandwidthMhz.isNotBlank()) {
                    PillBadge(text = "${radio.bandwidthMhz} MHz")
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue(
                label = "RSRP",
                value = radio.rsrpDbm?.let { "$it dBm" } ?: "—",
                valueColor = rsrpColor(radio.rsrpDbm),
                modifier = Modifier.weight(1f),
            )
            MetricKeyValue(
                label = "SINR",
                value = radio.sinrDb?.let { "$it dB" } ?: "—",
                valueColor = sinrColor(radio.sinrDb),
                modifier = Modifier.weight(1f),
            )
            MetricKeyValue(
                label = "RSRQ",
                value = radio.rsrqDb?.let { "$it dB" } ?: "—",
                modifier = Modifier.weight(1f),
            )
            MetricKeyValue(
                label = "RSSI",
                value = radio.rssiDbm?.let { "$it dBm" } ?: "—",
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue("PCI", radio.pci, modifier = Modifier.weight(1f))
            MetricKeyValue("Freq", radio.earfcnOrArfcn, modifier = Modifier.weight(1f))
            MetricKeyValue("CQI", radio.cqi, modifier = Modifier.weight(1f))
            MetricKeyValue("Rank", radio.rank, modifier = Modifier.weight(1f))
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue(
                label = "DL / UL MCS",
                value = if (radio.dlMcs.isNotBlank() || radio.ulMcs.isNotBlank()) {
                    "${radio.dlMcs.ifBlank { "-" }} / ${radio.ulMcs.ifBlank { "-" }}"
                } else "—",
                modifier = Modifier.weight(1f),
            )
            MetricKeyValue(
                label = "QAM",
                value = if (radio.dlQam.isNotBlank() || radio.ulQam.isNotBlank()) {
                    "${radio.dlQam.ifBlank { "-" }} / ${radio.ulQam.ifBlank { "-" }}"
                } else "—",
                modifier = Modifier.weight(1f),
            )
            MetricKeyValue(
                label = "BLER",
                value = radio.bler.takeIf { it.isNotBlank() }?.let { "$it%" } ?: "—",
                modifier = Modifier.weight(1f),
            )
        }

        if (radio.enbId.isNotBlank() || radio.cellId.isNotBlank() || radio.mimo.isNotBlank()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (radio.enbId.isNotBlank()) MetricKeyValue("eNodeB", radio.enbId, modifier = Modifier.weight(1f))
                if (radio.cellId.isNotBlank()) MetricKeyValue("Cell ID", radio.cellId, modifier = Modifier.weight(1f))
                if (radio.mimo.isNotBlank()) MetricKeyValue("MIMO", radio.mimo, modifier = Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BandLockEditorCard(
    state: BandLockState,
    busy: Boolean,
    onSave: (BandLockState) -> Unit,
) {
    var nrOn by remember(state) { mutableStateOf(state.band5gEnabled) }
    var nrSelected by remember(state) { mutableStateOf(state.locked5gBands) }
    var lteOn by remember(state) { mutableStateOf(state.band4gEnabled) }
    var lteSelected by remember(state) { mutableStateOf(state.locked4gBands) }

    DeckCard {
        Text("Band Lock", style = MaterialTheme.typography.titleMedium)

        if (state.supported5gBands.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("5G NR Band Lock", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = nrOn, onCheckedChange = { nrOn = it })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.supported5gBands.forEach { b ->
                    val chosen = b in nrSelected
                    FilterChip(
                        selected = chosen,
                        onClick = {
                            nrSelected = if (chosen) nrSelected - b else nrSelected + b
                        },
                        label = { Text("n$b") },
                    )
                }
            }
        }

        if (state.supported4gBands.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("4G LTE Band Lock", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = lteOn, onCheckedChange = { lteOn = it })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.supported4gBands.forEach { b ->
                    val chosen = b in lteSelected
                    FilterChip(
                        selected = chosen,
                        onClick = {
                            lteSelected = if (chosen) lteSelected - b else lteSelected + b
                        },
                        label = { Text("B$b") },
                    )
                }
            }
        }

        Button(
            onClick = {
                onSave(
                    state.copy(
                        band5gEnabled = nrOn,
                        locked5gBands = nrSelected,
                        band4gEnabled = lteOn,
                        locked4gBands = lteSelected,
                    ),
                )
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply Band Lock")
        }
    }
}

@Composable
private fun CellLockEditorCard(
    state: CellLockState,
    busy: Boolean,
    onSave: (isNr: Boolean, enabled: Boolean, entries: List<CellLockEntry>) -> Unit,
) {
    var nrEnabled by remember(state) { mutableStateOf(state.nrLockEnabled) }
    var nrBand by remember(state) { mutableStateOf(state.nrEntries.firstOrNull()?.band ?: state.currentNrBand) }
    var nrFreq by remember(state) { mutableStateOf(state.nrEntries.firstOrNull()?.freq ?: state.currentNrFreq) }
    var nrPci by remember(state) { mutableStateOf(state.nrEntries.firstOrNull()?.pci ?: state.currentNrPci) }

    DeckCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("5G Physical Cell Lock", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Status: ${state.nrStatus}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = nrEnabled, onCheckedChange = { nrEnabled = it })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = nrBand,
                onValueChange = { nrBand = it },
                label = { Text("Band") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = nrFreq,
                onValueChange = { nrFreq = it },
                label = { Text("ARFCN") },
                singleLine = true,
                modifier = Modifier.weight(1.3f),
            )
            OutlinedTextField(
                value = nrPci,
                onValueChange = { nrPci = it },
                label = { Text("PCI") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        Button(
            onClick = {
                onSave(
                    true,
                    nrEnabled,
                    listOf(CellLockEntry(band = nrBand.trim(), freq = nrFreq.trim(), pci = nrPci.trim())),
                )
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Apply 5G Cell Lock")
        }
    }
}
