package dev.mattdev0.celldeck.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mattdev0.celldeck.model.ClientDevice
import dev.mattdev0.celldeck.model.ConnectionInterface
import dev.mattdev0.celldeck.ui.components.DeckCard
import dev.mattdev0.celldeck.ui.components.PillBadge
import dev.mattdev0.celldeck.ui.theme.TabularNumeralStyle

private enum class DeviceFilter(val label: String) {
    ALL("All"),
    WIFI_5("5 GHz"),
    WIFI_24("2.4 GHz"),
    LAN("LAN"),
}

@Composable
fun DevicesScreen(
    devices: List<ClientDevice>,
    onRefresh: () -> Unit,
) {
    var filter by remember { mutableStateOf(DeviceFilter.ALL) }
    val filtered = remember(devices, filter) {
        when (filter) {
            DeviceFilter.ALL -> devices
            DeviceFilter.WIFI_5 -> devices.filter { it.iface == ConnectionInterface.WIFI_5G }
            DeviceFilter.WIFI_24 -> devices.filter { it.iface == ConnectionInterface.WIFI_24G }
            DeviceFilter.LAN -> devices.filter { it.iface == ConnectionInterface.LAN }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Connected Devices", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "${devices.size} active",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh devices")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeviceFilter.entries.forEach { option ->
                FilterChip(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text(option.label) },
                )
            }
        }

        if (filtered.isEmpty()) {
            DeckCard {
                Text(
                    "No devices in this category.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filtered, key = { it.mac }) { client ->
                    DeviceCard(client)
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(client: ClientDevice) {
    DeckCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (client.iface == ConnectionInterface.LAN) Icons.Rounded.Lan else Icons.Rounded.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = client.hostname,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = listOfNotNull(
                            client.ip.takeIf { it.isNotBlank() },
                            client.mac,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            PillBadge(
                text = when (client.iface) {
                    ConnectionInterface.WIFI_5G -> "5G"
                    ConnectionInterface.WIFI_24G -> "2.4G"
                    ConnectionInterface.LAN -> "LAN"
                    ConnectionInterface.UNKNOWN -> "Client"
                },
            )
        }

        if (client.rssiDbm != null || client.txRateMbps != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                client.rssiDbm?.let { rssi ->
                    Text(
                        text = "RSSI $rssi dBm",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                client.txRateMbps?.let { tx ->
                    Text(
                        text = "Live TX $tx Mbps",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                client.rxRateMbps?.let { rx ->
                    Text(
                        text = "RX $rx Mbps",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
