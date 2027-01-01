package com.methos.pwndroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.methos.pwndroid.marauder.AccessPoint
import com.methos.pwndroid.marauder.Loot
import com.methos.pwndroid.marauder.LootKind

private val INK = Color(0xFF111111)     // "e-ink" black
private val PAPER = Color(0xFFF2F2EC)   // off-white display
private val PANEL = Color(0xFF1A1A1A)   // dark controls strip

private fun uptime(since: Long): String {
    if (since == 0L) return "00:00:00"
    val s = ((System.currentTimeMillis() - since) / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
}

@Composable
fun FaceScreen(
    vm: PwnViewModel,
    onEnsureBlePerms: () -> Unit,
    onPickLoot: () -> Unit,
    onExportLog: () -> Unit,
) {
    val connected by vm.connected.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val aps by vm.accessPoints.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val aggressive by vm.aggressive.collectAsStateWithLifecycle()
    val useBle by vm.useBle.collectAsStateWithLifecycle()
    val loot by vm.loot.collectAsStateWithLifecycle()
    val tick by vm.tick.collectAsStateWithLifecycle()
    val since by vm.connectedSince.collectAsStateWithLifecycle()
    val eapol by vm.eapol.collectAsStateWithLifecycle()
    val friends by vm.friends.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().background(INK)) {

        // ---- The Pwnagotchi "e-ink" display ----
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(PAPER)
                .padding(12.dp)
        ) {
            // Top status bar
            Text(
                "APS ${aps.size}   EAPOL $eapol   UP ${uptime(since)}",
                color = INK, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
            )
            Spacer(Modifier.padding(2.dp))
            Divider(color = INK, thickness = 1.dp)

            // Face
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
                Column {
                    Text(
                        Face.of(mode, connected, tick),
                        color = INK, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold, fontSize = 40.sp,
                    )
                    Spacer(Modifier.padding(6.dp))
                    Text(
                        "pwnagotchi>",
                        color = INK, fontFamily = FontFamily.Monospace, fontSize = 14.sp,
                    )
                    Text(
                        Face.line(mode, connected),
                        color = INK, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    )
                }
            }

            // Bottom stats bar
            Divider(color = INK, thickness = 1.dp)
            Spacer(Modifier.padding(2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("PWND ${loot.size}   FRIEND $friends", color = INK,
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Text(mode.name.lowercase(), color = INK,
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
        }

        // ---- Controls strip ----
        Column(
            Modifier.fillMaxWidth().background(PANEL).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = useBle, enabled = !connected,
                    onCheckedChange = { on -> vm.setUseBle(on); if (on) onEnsureBlePerms() })
                Text(if (useBle) "link: BLE (pick device)" else "link: USB-OTG (wired)",
                    color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!connected) Button(onClick = vm::onConnect) { Text("Connect") }
                else if (running) Button(onClick = vm::stopAgent) { Text("Stop") }
                else Button(onClick = vm::startAgent) { Text("Start") }
                Button(onClick = vm::scanOnce, enabled = connected && !running) { Text("Scan") }
                Button(onClick = onPickLoot) { Text("Loot") }
            }

            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = aggressive, onCheckedChange = vm::setAggressive)
                Text("deauth (authorized targets only)",
                    color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }

            if (loot.isNotEmpty()) {
                Text("loot", color = Color(0xFFFFCC66),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
                    items(loot) { l -> LootRow(l) }
                }
            }
            val selected by vm.selectedBssid.collectAsStateWithLifecycle()
            // Pinned-target row + manual deauth (authorized only).
            selected?.let { sel ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("target: $sel", color = Color(0xFFFFCC66),
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                        modifier = Modifier.weight(1f))
                    Button(enabled = connected && aggressive && !running, onClick = vm::deauthSelected) {
                        Text("Deauth target")
                    }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 140.dp)) {
                items(aps) { ap -> ApRow(ap, ap.bssid == selected) { vm.selectAp(ap.bssid) } }
            }

            // ---- Raw console + command box (probe the device) ----
            val console by vm.console.collectAsStateWithLifecycle()
            var cmd by remember { mutableStateOf("") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("console", color = Color(0xFF66FF99),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                TextButton(onClick = onExportLog, enabled = console.isNotEmpty()) {
                    Text("Export log", fontSize = 12.sp)
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 180.dp).background(Color(0xFF0C0C0C)).padding(6.dp),
                reverseLayout = true,
            ) {
                items(console.asReversed()) { lineText ->
                    Text(lineText, color = Color(0xFF9EFF9E),
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = cmd, onValueChange = { cmd = it },
                    singleLine = true, modifier = Modifier.weight(1f),
                    label = { Text("command (e.g. scanap)") },
                )
                Button(
                    enabled = connected && cmd.isNotBlank(),
                    onClick = { vm.sendCommand(cmd.trim()); cmd = "" },
                ) { Text("Send") }
            }
        }
    }

    // ---- BLE device picker ----
    val showPicker by vm.showPicker.collectAsStateWithLifecycle()
    if (showPicker) {
        val devices by vm.bleDevices.collectAsStateWithLifecycle()
        val scanning by vm.scanningBle.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = vm::dismissPicker,
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::dismissPicker) { Text("Cancel") } },
            title = { Text(if (scanning) "Scanning for BLE devices…" else "Pick your device") },
            text = {
                if (devices.isEmpty()) {
                    Text(if (scanning) "Looking…"
                         else "Nothing found. Is the Biscuit on and advertising BLE? It may only expose USB — try the USB link.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(devices) { d ->
                            TextButton(onClick = { vm.pickBleDevice(d.address) }) {
                                Text("${d.name}   ${d.rssi}dBm\n${d.address}",
                                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun ApRow(ap: AccessPoint, selected: Boolean, onClick: () -> Unit) {
    Text(
        (if (selected) "▸ " else "  ") +
            "%-18s %4ddBm ch%-3d %s".format(ap.ssid.take(18), ap.rssi, ap.channel, ap.bssid),
        color = if (selected) Color(0xFFFFCC66) else Color(0xFFDDDDDD),
        fontFamily = FontFamily.Monospace, fontSize = 11.sp,
        modifier = Modifier.fillMaxWidth()
            .background(if (selected) Color(0xFF2A2A1A) else Color.Transparent)
            .clickable { onClick() }.padding(vertical = 2.dp),
    )
}

@Composable
private fun LootRow(l: Loot) {
    val tag = if (l.kind == LootKind.PMKID) "PMKID" else "HSHAKE"
    Text(
        "%-6s %-18s %s".format(tag, l.bssid, l.fileName),
        color = Color(0xFFFFCC66), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
    )
}
