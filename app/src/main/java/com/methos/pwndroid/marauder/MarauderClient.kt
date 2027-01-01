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
 * run each command by hand, and adjust [tryParseAp] to fit what you see.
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

    /** Raw console: everything sent (>> …) and received, for probing the device. */
    private val _console = MutableStateFlow<List<String>>(emptyList())
    val console: StateFlow<List<String>> = _console.asStateFlow()

    private fun appendConsole(s: String) {
        val next = _console.value + s
        _console.value = if (next.size > 200) next.takeLast(200) else next
    }

    /** Send an arbitrary command typed by the user (for reverse-engineering BLE). */
    suspend fun sendRaw(cmd: String) {
        appendConsole(">> $cmd")
        serial.send(cmd)
    }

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
        appendConsole(line)                       // capture everything for the console
        if (line.startsWith("!STATUS ")) {        // progress, not an error
            _status.value = line.removePrefix("!STATUS ").trim()
            return
        }
        if (line.startsWith("!ERR")) {
            _mode.value = Mode.ERROR
            _status.value = line.removePrefix("!ERR ").trim()
            return
        }
        tryParseAp(line)?.let { upsertAp(it) }
        // Station parsing omitted from the skeleton; parse it the same manual way.
    }

    /**
     * Parse an AP line WITHOUT a compiled regex. Android's ICU regex engine is
     * fussy, and a bad pattern in a companion `val` crashes the app at launch,
     * so we tokenize by hand. Expected shape: "0: MyWifi (-53) [AA:BB:..:FF] 6".
     * Anything that doesn't fit returns null and is ignored.
     */
    private fun tryParseAp(line: String): AccessPoint? = try {
        val sep = line.indexOfFirst { it == ':' || it == '.' }
        val index = if (sep > 0) line.substring(0, sep).trim().toIntOrNull() else null
        if (index == null) null
        else {
            val paren = line.indexOf('(')
            val parenEnd = line.indexOf(')', paren + 1)
            val rssi = if (paren in 0 until parenEnd)
                line.substring(paren + 1, parenEnd).trim().toIntOrNull() ?: 0 else 0
            val lb = line.indexOf('[')
            val rb = line.indexOf(']', lb + 1)
            val bssid = if (lb >= 0 && rb > lb) line.substring(lb + 1, rb).trim()
                        else findMac(line)
            if (bssid == null) null
            else {
                val ssid = if (paren > sep && sep >= 0)
                    line.substring(sep + 1, paren).trim().ifBlank { "<hidden>" } else "<hidden>"
                val channel = line.trim().split(' ', '\t', '\n')
                    .lastOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
                    ?.toIntOrNull() ?: 0
                AccessPoint(index, ssid, bssid, channel, rssi)
            }
        }
    } catch (e: Exception) {
        null
    }

    /** Find a MAC-shaped token (17 chars, five colons, hex) without regex. */
    private fun findMac(s: String): String? {
        for (tok in s.split(' ', '\t', '[', ']', '\n')) {
            val t = tok.trim()
            if (t.length == 17 && t.count { it == ':' } == 5 &&
                t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) return t
        }
        return null
    }

    private fun upsertAp(ap: AccessPoint) {
        val current = _aps.value.toMutableList()
        val at = current.indexOfFirst { it.index == ap.index }
        if (at >= 0) current[at] = ap else current.add(ap)
        _aps.value = current.sortedByDescending { it.rssi }
    }
}
