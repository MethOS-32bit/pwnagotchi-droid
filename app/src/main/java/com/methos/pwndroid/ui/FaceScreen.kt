package com.methos.pwndroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.methos.pwndroid.marauder.AccessPoint
import com.methos.pwndroid.marauder.Loot
import com.methos.pwndroid.marauder.LootKind
import com.methos.pwndroid.marauder.Mode

private fun faceFor(mode: Mode, connected: Boolean): String = when {
    !connected -> "(⌐■_■)  zZz"
    mode == Mode.SCANNING -> "(⊙_☉)  look"
    mode == Mode.SNIFFING -> "(◕‿◕)  hear"
    mode == Mode.ATTACKING -> "(☠_☠)  pwn!"
    mode == Mode.ERROR -> "(✖╭╮✖)  err"
    else -> "(•‿‿•)  idle"
}

@Composable
fun FaceScreen(
    vm: PwnViewModel,
    onEnsureBlePerms: () -> Unit,
    onPickLoot: () -> Unit,
) {
    val connected by vm.connected.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val aps by vm.accessPoints.collectAsStateWithLifecycle()
    val epoch by vm.epoch.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val aggressive by vm.aggressive.collectAsStateWithLifecycle()
    val useBle by vm.useBle.collectAsStateWithLifecycle()
    val loot by vm.loot.collectAsStateWithLifecycle()

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF101010))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = faceFor(mode, connected),
            color = Color(0xFF00FF66),
            fontFamily = FontFamily.Monospace,
            fontSize = 34.sp,
        )
        Text(
            text = "epoch $epoch  •  $status  •  APs ${aps.size}  •  loot ${loot.size}",
            color = Color(0xFF66FF99),
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
        )

        // Transport picker (only meaningful before connecting).
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(
                checked = useBle,
                enabled = !connected,
                onCheckedChange = { on ->
                    vm.setUseBle(on)
                    if (on) onEnsureBlePerms()
                },
            )
            Text(
                if (useBle) "link: BLE (wireless)" else "link: USB-OTG (wired)",
                color = Color(0xFFBBBBBB),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!connected) {
                Button(onClick = vm::connect) { Text("Connect") }
            } else if (running) {
                Button(onClick = vm::stopAgent) { Text("Stop") }
            } else {
                Button(onClick = vm::startAgent) { Text("Start") }
            }
            Button(onClick = vm::scanOnce, enabled = connected) { Text("Scan") }
            Button(onClick = onPickLoot) { Text("Load loot") }
        }

        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = aggressive, onCheckedChange = vm::setAggressive)
            Text(
                "deauth (authorized targets only)",
                color = Color(0xFFBBBBBB),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
        }

        if (loot.isNotEmpty()) {
            Text("loot", color = Color(0xFF00FF66),
                fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            LazyColumn(Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(loot) { l -> LootRow(l) }
            }
        }

        Text("access points", color = Color(0xFF00FF66),
            fontFamily = FontFamily.Monospace, fontSize = 14.sp)
        LazyColumn(Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(aps) { ap -> ApRow(ap) }
        }
    }
}

@Composable
private fun ApRow(ap: AccessPoint) {
    Text(
        text = "%2d %-20s %4ddBm ch%-3d %s"
            .format(ap.index, ap.ssid.take(20), ap.rssi, ap.channel, ap.bssid),
        color = Color(0xFFDDDDDD),
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
    )
}

@Composable
private fun LootRow(l: Loot) {
    val tag = if (l.kind == LootKind.PMKID) "PMKID" else "HSHAKE"
    Text(
        text = "%-6s %-18s %s".format(tag, l.bssid, l.fileName),
        color = Color(0xFFFFCC66),
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
    )
}
