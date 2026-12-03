package dev.mattdev0.celldeck.ui.tools

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.mattdev0.celldeck.domain.WifiQrFormatter
import dev.mattdev0.celldeck.model.DashboardState
import dev.mattdev0.celldeck.model.DiagToolMode
import dev.mattdev0.celldeck.model.DiagnosticState
import dev.mattdev0.celldeck.model.RouterProfile
import dev.mattdev0.celldeck.model.SmsBoxState
import dev.mattdev0.celldeck.model.SmsMessage
import dev.mattdev0.celldeck.model.WifiBandConfig
import dev.mattdev0.celldeck.model.WifiState
import dev.mattdev0.celldeck.platform.generateQrImageBitmap
import dev.mattdev0.celldeck.ui.components.DeckCard
import dev.mattdev0.celldeck.ui.components.MetricKeyValue
import dev.mattdev0.celldeck.ui.components.PillBadge
import dev.mattdev0.celldeck.ui.components.RebootConfirmDialog
import dev.mattdev0.celldeck.ui.theme.MonospaceOutputStyle

enum class ToolsSection(val label: String) {
    PING_TRACE("Ping & Trace"),
    SMS("SMS"),
    WIFI_QR("Wi-Fi & QR"),
    ROUTER("Router Info"),
}

@Composable
fun ToolsScreen(
    initialSection: ToolsSection,
    activeProfile: RouterProfile?,
    profiles: List<RouterProfile>,
    dashboard: DashboardState,
    diagnostics: DiagnosticState,
    sms: SmsBoxState,
    wifi: WifiState,
    busyAction: Boolean,
    onStartPing: (String, Int) -> Unit,
    onStartTrace: (String) -> Unit,
    onStopDiag: () -> Unit,
    onClearDiag: () -> Unit,
    onRefreshSms: () -> Unit,
    onMarkSmsRead: (Int) -> Unit,
    onSendSms: (String, String, (Result<Unit>) -> Unit) -> Unit,
    onDeleteSms: (Int?, Boolean, Boolean) -> Unit,
    onRefreshWifi: () -> Unit,
    onSaveWifi: (WifiBandConfig) -> Unit,
    onSelectProfile: (String) -> Unit,
    onEditProfile: (RouterProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onAddRouter: () -> Unit,
    onReboot: () -> Unit,
) {
    var section by remember(initialSection) { mutableStateOf(initialSection) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Tools", style = MaterialTheme.typography.titleLarge)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolsSection.entries.forEach { item ->
                val label = if (item == ToolsSection.SMS && sms.unreadCount > 0) {
                    "SMS (${sms.unreadCount})"
                } else {
                    item.label
                }
                FilterChip(
                    selected = section == item,
                    onClick = { section = item },
                    label = { Text(label) },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (section) {
                ToolsSection.PING_TRACE -> PingTracePane(
                    state = diagnostics,
                    onStartPing = onStartPing,
                    onStartTrace = onStartTrace,
                    onStop = onStopDiag,
                    onClear = onClearDiag,
                )
                ToolsSection.SMS -> SmsPane(
                    sms = sms,
                    busy = busyAction,
                    onRefresh = onRefreshSms,
                    onMarkRead = onMarkSmsRead,
                    onSend = onSendSms,
                    onDelete = onDeleteSms,
                )
                ToolsSection.WIFI_QR -> WifiEditorPane(
                    wifi = wifi,
                    busy = busyAction,
                    onRefresh = onRefreshWifi,
                    onSave = onSaveWifi,
                )
                ToolsSection.ROUTER -> RouterInfoPane(
                    activeProfile = activeProfile,
                    profiles = profiles,
                    dashboard = dashboard,
                    busy = busyAction,
                    onSelectProfile = onSelectProfile,
                    onEditProfile = onEditProfile,
                    onDeleteProfile = onDeleteProfile,
                    onAddRouter = onAddRouter,
                    onReboot = onReboot,
                )
            }
        }
    }
}

@Composable
private fun PingTracePane(
    state: DiagnosticState,
    onStartPing: (String, Int) -> Unit,
    onStartTrace: (String) -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
) {
    var mode by remember(state.mode) { mutableStateOf(state.mode) }
    var hostInput by remember { mutableStateOf(state.targetHost.ifBlank { "8.8.8.8" }) }
    var countInput by remember { mutableStateOf(state.pingCount.toString()) }

    DeckCard {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = mode == DiagToolMode.PING,
                onClick = { mode = DiagToolMode.PING },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
            ) { Text("Ping") }
            SegmentedButton(
                selected = mode == DiagToolMode.TRACEROUTE,
                onClick = { mode = DiagToolMode.TRACEROUTE },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
            ) { Text("Traceroute") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("8.8.8.8", "1.1.1.1", "google.com").forEach { preset ->
                FilterChip(
                    selected = hostInput == preset,
                    onClick = { hostInput = preset },
                    label = { Text(preset) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = { Text("Host or IP") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            if (mode == DiagToolMode.PING) {
                OutlinedTextField(
                    value = countInput,
                    onValueChange = { countInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Count") },
                    singleLine = true,
                    modifier = Modifier.width(88.dp),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (mode == DiagToolMode.PING) {
                        onStartPing(hostInput, countInput.toIntOrNull() ?: 4)
                    } else {
                        onStartTrace(hostInput)
                    }
                },
                enabled = !state.running && hostInput.isNotBlank(),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Run")
            }
            if (state.running) {
                OutlinedButton(onClick = onStop) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop")
                }
            } else if (state.rawOutput.isNotBlank()) {
                TextButton(onClick = onClear) {
                    Text("Clear")
                }
            }
        }
    }

    state.summary?.let { s ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            s.avgMs?.let { PillBadge("Avg ${String.format("%.1f", it)} ms") }
            s.minMs?.let { PillBadge("Min ${String.format("%.1f", it)} ms") }
            PillBadge("${s.lossPercent}% loss")
        }
    }

    if (state.rawOutput.isNotBlank() || state.errorMessage != null) {
        DeckCard(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            if (state.running) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Running on router...", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = state.errorMessage ?: state.rawOutput,
                style = MonospaceOutputStyle,
            )
        }
    }
}

@Composable
private fun SmsPane(
    sms: SmsBoxState,
    busy: Boolean,
    onRefresh: () -> Unit,
    onMarkRead: (Int) -> Unit,
    onSend: (String, String, (Result<Unit>) -> Unit) -> Unit,
    onDelete: (Int?, Boolean, Boolean) -> Unit,
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    var showOutbox by remember { mutableStateOf(false) }
    var showCompose by remember { mutableStateOf(false) }
    var selectedMessage by remember { mutableStateOf<SmsMessage?>(null) }

    val messages = if (showOutbox) sms.outbox else sms.inbox

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !showOutbox,
                onClick = { showOutbox = false },
                label = { Text("Inbox (${sms.inbox.size})") },
            )
            FilterChip(
                selected = showOutbox,
                onClick = { showOutbox = true },
                label = { Text("Outbox (${sms.outbox.size})") },
            )
        }
        Row {
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh SMS")
            }
            FilledTonalButton(onClick = { showCompose = true }, enabled = !sms.outboxFull) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("New")
            }
        }
    }

    if (messages.isEmpty()) {
        DeckCard {
            Text(
                text = if (showOutbox) "Outbox is empty." else "Inbox is empty.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        messages.forEach { msg ->
            DeckCard(
                modifier = Modifier.clickable {
                    selectedMessage = msg
                    if (!msg.isRead) onMarkRead(msg.index)
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        if (!msg.isRead) {
                            Icon(
                                Icons.Rounded.MarkEmailUnread,
                                contentDescription = "Unread",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = msg.phoneNumber,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        text = msg.timestamp,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = msg.body,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                )
            }
        }
    }

    selectedMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { selectedMessage = null },
            title = { Text(msg.phoneNumber) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        msg.timestamp,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(msg.body, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMessage = null }) { Text("Close") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onDelete(msg.index, msg.isOutbox, false)
                        selectedMessage = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Delete")
                }
            },
        )
    }

    if (showCompose) {
        var phone by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        var sendError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showCompose = false },
            title = { Text("Send SMS") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        label = { Text("Recipient Number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text("Message") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    sendError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && phone.isNotBlank() && body.isNotBlank(),
                    onClick = {
                        onSend(phone, body) { res ->
                            res.onSuccess { showCompose = false }
                                .onFailure { sendError = it.message ?: "Failed to send SMS" }
                        }
                    },
                ) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { showCompose = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun WifiEditorPane(
    wifi: WifiState,
    busy: Boolean,
    onRefresh: () -> Unit,
    onSave: (WifiBandConfig) -> Unit,
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    var selected5g by remember { mutableStateOf(true) }
    val current = if (selected5g) wifi.band5 ?: wifi.band24 else wifi.band24 ?: wifi.band5
    val clipboard = LocalClipboardManager.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selected5g,
                onClick = { selected5g = true },
                label = { Text("5 GHz") },
            )
            FilterChip(
                selected = !selected5g,
                onClick = { selected5g = false },
                label = { Text("2.4 GHz") },
            )
        }
        IconButton(onClick = onRefresh) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Wi-Fi")
        }
    }

    if (current == null) {
        DeckCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }

    var enabled by remember(current) { mutableStateOf(current.enabled) }
    var ssid by remember(current) { mutableStateOf(current.ssid) }
    var password by remember(current) { mutableStateOf(current.password) }
    var broadcast by remember(current) { mutableStateOf(current.broadcastSsid) }
    var showPass by remember { mutableStateOf(false) }

    DeckCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (current.is5GHz) "5 GHz Radio" else "2.4 GHz Radio",
                style = MaterialTheme.typography.titleMedium,
            )
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        OutlinedTextField(
            value = ssid,
            onValueChange = { ssid = it },
            label = { Text("Network Name (SSID)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Wi-Fi Password") },
            singleLine = true,
            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                Row {
                    IconButton(onClick = { showPass = !showPass }) {
                        Icon(
                            if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Show/hide password",
                        )
                    }
                    IconButton(onClick = { clipboard.setText(AnnotatedString(password)) }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy password")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Broadcast SSID", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = broadcast, onCheckedChange = { broadcast = it })
        }

        Button(
            onClick = {
                onSave(
                    current.copy(
                        enabled = enabled,
                        ssid = ssid.trim(),
                        password = password,
                        broadcastSsid = broadcast,
                    ),
                )
            },
            enabled = !busy && ssid.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save Wi-Fi Settings", fontWeight = FontWeight.SemiBold)
        }
    }

    val qrBitmap = remember(ssid, password, current.authType) {
        generateQrImageBitmap(
            WifiQrFormatter.format(current.copy(ssid = ssid, password = password)),
            sizePx = 420,
        )
    }
    if (qrBitmap != null) {
        DeckCard {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Scan to Join Wi-Fi", style = MaterialTheme.typography.titleMedium)
                Surface(shape = RoundedCornerShape(12.dp), color = Color.White) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = "Wi-Fi QR Code",
                        modifier = Modifier.size(180.dp).padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RouterInfoPane(
    activeProfile: RouterProfile?,
    profiles: List<RouterProfile>,
    dashboard: DashboardState,
    busy: Boolean,
    onSelectProfile: (String) -> Unit,
    onEditProfile: (RouterProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onAddRouter: () -> Unit,
    onReboot: () -> Unit,
) {
    var showRebootConfirm by remember { mutableStateOf(false) }

    DeckCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Saved Routers", style = MaterialTheme.typography.titleMedium)
            FilledTonalButton(onClick = onAddRouter) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
        }

        profiles.forEachIndexed { idx, p ->
            if (idx > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
            val isActive = p.id == activeProfile?.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectProfile(p.id) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        if (isActive) PillBadge("Active")
                    }
                    Text(
                        "${p.model.displayName} · ${p.host} · ${p.username}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { onEditProfile(p) }) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit router")
                }
                if (profiles.size > 1) {
                    IconButton(onClick = { onDeleteProfile(p.id) }) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Delete router",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    val info = dashboard.deviceInfo
    DeckCard {
        Text("Hardware & Firmware", style = MaterialTheme.typography.titleMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue("ODU", info.boardType, modifier = Modifier.weight(1f))
            MetricKeyValue("ODU FW", info.firmwareVersion, modifier = Modifier.weight(1f))
        }
        if (info.iduModel.isNotBlank() || info.iduFirmwareVersion.isNotBlank()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricKeyValue("IDU", info.iduModel, modifier = Modifier.weight(1f))
                MetricKeyValue("IDU FW", info.iduFirmwareVersion, modifier = Modifier.weight(1f))
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue("WAN IP", dashboard.wanIp, modifier = Modifier.weight(1f))
            MetricKeyValue("LAN IP", dashboard.lanIp, modifier = Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricKeyValue("IMEI", info.imei, modifier = Modifier.weight(1f))
            MetricKeyValue("SIM Slot", info.simSlot, modifier = Modifier.weight(1f))
        }
        if (info.iccid.isNotBlank()) {
            MetricKeyValue("ICCID", info.iccid)
        }
        if (info.eid.isNotBlank()) {
            MetricKeyValue("eSIM EID", info.eid)
        }
    }

    OutlinedButton(
        onClick = { showRebootConfirm = true },
        enabled = !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Reboot Router")
    }

    if (showRebootConfirm) {
        RebootConfirmDialog(
            routerName = activeProfile?.name ?: "Router",
            onConfirm = {
                showRebootConfirm = false
                onReboot()
            },
            onDismiss = { showRebootConfirm = false },
        )
    }
}
