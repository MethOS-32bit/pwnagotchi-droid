package com.methos.pwndroid.marauder

import com.methos.pwndroid.serial.SerialTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Wraps the ESP32 Marauder serial CLI in typed calls and parses its text output
 * into [AccessPoint] / [Station] / [Loot] objects.
 *
 * NOTE ON COMMANDS & PARSING:
 * Marauder's CLI wording and output format vary between firmware builds (v8, C5, etc).
 * The command strings and regexes below match common builds but are the FIRST thing
 * to verify against YOUR Biscuit's actual serial output. Hook a terminal to the device,
 * run each command by hand, and adjust [LINE_AP] / [LINE_STA] to fit what you see.
 */
class MarauderClient(
    private val serial: SerialTransport,
    private val scope: CoroutineScope,
) {
    private val _aps = MutableStateFlow<List<AccessPoint>>(emptyList())
    val accessPoints: StateFlow<List<AccessPoint>> = _aps.asStateFlow()

    private val _mode = MutableStateFlow(Mode.IDLE)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    private val _status = MutableStateFlow("booting…")
    val status: StateFlow<String> = _status.asStateFlow()

    init {
        // Continuously fold incoming serial lines into state.
        scope.launch {
            serial.lines.collect { line -> onLine(line) }
        }
    }

    // ---- Commands ----------------------------------------------------------

    /** Passive scan for access points. */
    suspend fun scanAps() {
        _aps.value = emptyList()
        _mode.value = Mode.SCANNING
        _status.value = "scanning APs"
        serial.send("scanap")
    }

    /** Ask the device to dump its current AP list so we can parse it. */
    suspend fun listAps() = serial.send("list -a")

    suspend fun stop() {
        _mode.value = Mode.IDLE
        _status.value = "idle"
        serial.send("stopscan")
    }

    /** Select an AP by its list index as a target for sniff/attack. */
    suspend fun select(index: Int) = serial.send("select -a $index")

    /** Capture EAPOL handshakes (the Pwnagotchi objective) to SD as PCAP. */
    suspend fun sniffHandshakes() {
        _mode.value = Mode.SNIFFING
        _status.value = "sniffing handshakes"
        serial.send("sniffpwn")
    }

    /** Capture PMKID to SD as PCAP. */
    suspend fun sniffPmkid() {
        _mode.value = Mode.SNIFFING
        _status.value = "sniffing PMKID"
        serial.send("sniffpmkid")
    }

    /**
     * Targeted deauth against the currently selected AP(s).
     * AUTHORIZED TESTING ONLY — networks you own or have written permission to test.
     * Call [select] first. The Agent pairs this with a sniffer to catch the reconnect.
     */
    suspend fun deauthSelected() {
        _mode.value = Mode.ATTACKING
        _status.value = "deauth (selected)"
        serial.send("attack -t deauth")
    }

    suspend fun setChannel(ch: Int) = serial.send("channel -s $ch")

    suspend fun clearList() {
        serial.send("clearlist -a")
        _aps.value = emptyList()
    }

    // ---- Parsing -----------------------------------------------------------

    private fun onLine(line: String) {
        if (line.startsWith("!ERR")) {
            _mode.value = Mode.ERROR
            _status.value = line.removePrefix("!ERR ").trim()
            return
        }
        LINE_AP.find(line)?.let { m ->
            val ap = AccessPoint(
                index = m.groupValues[1].toInt(),
                ssid = m.groupValues[2].ifBlank { "<hidden>" },
                rssi = m.groupValues[3].toIntOrNull() ?: 0,
                bssid = m.groupValues[4],
                channel = m.groupValues[5].toIntOrNull() ?: 0,
            )
            upsertAp(ap)
        }
        // Station parsing omitted from the skeleton; add LINE_STA the same way.
    }

    private fun upsertAp(ap: AccessPoint) {
        val current = _aps.value.toMutableList()
        val at = current.indexOfFirst { it.index == ap.index }
        if (at >= 0) current[at] = ap else current.add(ap)
        _aps.value = current.sortedByDescending { it.rssi }
    }

    companion object {
        // Example match: "0: MyWifi (-53) [AA:BB:CC:DD:EE:FF] 6"
        // index:   ^^                                         channel
        //        ssid   rssi            bssid
        private val LINE_AP = Regex(
            """^\s*(\d+)\s*[:.]\s*(.*?)\s*\(\s*(-?\d+)\s*\)\s*\[?([0-9A-Fa-f:]{17})\]?\s*(\d+)?"""
        )
    }
}
