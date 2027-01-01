package com.methos.pwndroid.marauder

import com.methos.pwndroid.serial.SerialTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Speaks the Biscuit BLE/serial line protocol (codehedge Biscuit-Wiki, GATT +
 * Commands reference). Messages are text, line-oriented, `TYPE:SUBTYPE:PAYLOAD\n`:
 *   - we WRITE   `CMD:…` lines to the Command characteristic
 *   - we RECEIVE `RSP / STATUS / DATA / ERROR / TIME` lines on the Response notify
 *
 * Authorized testing only for attack commands — networks you own or may test.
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

    /** Live EAPOL frames seen (from DATA:STATS) — handshake material, no files needed. */
    private val _eapol = MutableStateFlow(0)
    val eapol: StateFlow<Int> = _eapol.asStateFlow()

    /** Nearby Pwnagotchi peers detected (from DATA:PWN) — "friends". */
    private val friendMacs = mutableSetOf<String>()
    private val _friends = MutableStateFlow(0)
    val friends: StateFlow<Int> = _friends.asStateFlow()

    /** Raw console: everything sent (>> …) and received, for probing the device. */
    private val _console = MutableStateFlow<List<String>>(emptyList())
    val console: StateFlow<List<String>> = _console.asStateFlow()

    private fun appendConsole(s: String) {
        val next = _console.value + s
        _console.value = if (next.size > 1000) next.takeLast(1000) else next
    }

    init {
        scope.launch { serial.lines.collect { onLine(it) } }
    }

    // ---- Commands (Biscuit CMD: protocol) ----------------------------------

    suspend fun scanAps() {
        _aps.value = emptyList()
        _mode.value = Mode.SCANNING
        _status.value = "scanning APs"
        send("CMD:scanap:")
    }

    suspend fun scanStations() { _status.value = "scanning stations"; send("CMD:scansta:") }

    suspend fun stop() {
        _mode.value = Mode.IDLE
        _status.value = "idle"
        send("CMD:stopscan:")
    }

    /**
     * Monitor packet counters (streams DATA:STATS incl. a live EAPOL counter).
     * This is the closest live "capture activity" signal over BLE; the actual
     * handshake PCAPs are written to the Biscuit's SD card (pull via Load loot).
     */
    suspend fun monitor() {
        _mode.value = Mode.SNIFFING
        _status.value = "monitoring (EAPOL)"
        send("CMD:packetcount:")
    }

    /** Detect nearby Pwnagotchi peers (streams DATA:PWN). Not handshake capture. */
    suspend fun detectPwnagotchi() {
        _status.value = "looking for friends"
        send("CMD:sniffpwn:")
    }

    /**
     * Broadcast deauth to one or more APs (max 25). AUTHORIZED TESTING ONLY.
     * Biscuit "basic" mode: each target is "BSSID,Channel"; entries joined by ';'.
     * (targeted mode would be "StationMAC,APBSSID,Channel" once we parse stations.)
     */
    suspend fun deauth(vararg aps: AccessPoint) {
        if (aps.isEmpty()) return
        _mode.value = Mode.ATTACKING
        _status.value = "deauth ${aps.size} AP(s)"
        val targets = aps.joinToString(";") { "${it.bssid},${it.channel}" }
        send("CMD:attack:type=deauth,mode=basic,targets=$targets")
    }

    /** Send a raw line the user typed (for probing). Newline is added by transport. */
    suspend fun sendRaw(cmd: String) = send(cmd)

    // Serialize all writes + pace them, so commands never flood the BLE link.
    private val sendMutex = Mutex()
    private suspend fun send(line: String) = sendMutex.withLock {
        appendConsole(">> $line")
        serial.send(line)
        delay(SEND_GAP_MS)
    }

    private companion object { const val SEND_GAP_MS = 150L }

    // ---- Incoming line handling --------------------------------------------

    private fun onLine(line: String) {
        appendConsole(line)
        when {
            line.startsWith("!STATUS ") -> _status.value = line.removePrefix("!STATUS ").trim()
            line.startsWith("!ERR") -> { _mode.value = Mode.ERROR; _status.value = line.removePrefix("!ERR ").trim() }
            line.startsWith("DATA:AP:") -> parseAp(line.removePrefix("DATA:AP:"))?.let { upsertAp(it) }
            line.startsWith("DATA:STATS:") -> parseStats(line.removePrefix("DATA:STATS:"))
            line.startsWith("DATA:PWN:") -> parsePwn(line.removePrefix("DATA:PWN:"))
            line.startsWith("STATUS:") -> handleStatus(line.removePrefix("STATUS:"))
            line.startsWith("ERROR") -> { _mode.value = Mode.ERROR; _status.value = line }
            // RSP / DATA:STA / DATA:PWN / TIME etc. are shown in the console only (for now)
        }
    }

    /** "code:message" — 1 Ready(done), 2 Busy, 5 Error, 6 Scan complete. */
    private fun handleStatus(rest: String) {
        val code = rest.substringBefore(':').toIntOrNull()
        val msg = rest.substringAfter(':', "")
        when (code) {
            1 -> { _mode.value = Mode.IDLE; _status.value = "ready" }
            2 -> _status.value = "busy"
            5 -> { _mode.value = Mode.ERROR; _status.value = msg.ifBlank { "error" } }
            6 -> { _mode.value = Mode.IDLE; _status.value = "scan complete" }
            else -> if (msg.isNotBlank()) _status.value = msg
        }
    }

    /**
     * Parse "SSID,BSSID,Channel,RSSI,Security" from the right, so an SSID that
     * itself contains commas still parses. No regex (Android ICU is fussy).
     */
    private fun parseAp(body: String): AccessPoint? {
        val f = body.split(",")
        if (f.size < 5) return null
        val security = f[f.size - 1]
        val rssi = f[f.size - 2].trim().toIntOrNull() ?: 0
        val channel = f[f.size - 3].trim().toIntOrNull() ?: 0
        val bssid = f[f.size - 4].trim()
        if (bssid.count { it == ':' } != 5) return null
        val ssid = f.subList(0, f.size - 4).joinToString(",").ifBlank { "<hidden>" }
        val existing = _aps.value.firstOrNull { it.bssid == bssid }?.index
        return AccessPoint(existing ?: _aps.value.size, ssid, bssid, channel, rssi)
    }

    /**
     * "Beacons,Probes,Deauths,Data,EAPOL,MinRSSI,MaxRSSI". The device's EAPOL is
     * cumulative per monitor session and RESETS when a new packetcount starts, so
     * we accumulate deltas into a session total that only grows.
     */
    private var lastEapol = 0
    private fun parseStats(body: String) {
        val f = body.split(",")
        if (f.size < 5) return
        val v = f[4].trim().toIntOrNull() ?: return
        val delta = if (v >= lastEapol) v - lastEapol else v  // v<last => counter reset
        if (delta > 0) _eapol.value = _eapol.value + delta
        lastEapol = v
    }

    /** "Name,MAC,Channel,RSSI,Identity,Pwnd" — a detected Pwnagotchi peer. */
    private fun parsePwn(body: String) {
        val f = body.split(",")
        if (f.size >= 2) {
            friendMacs.add(f[1].trim())
            _friends.value = friendMacs.size
        }
    }

    private fun upsertAp(ap: AccessPoint) {
        val current = _aps.value.toMutableList()
        val at = current.indexOfFirst { it.bssid == ap.bssid }
        if (at >= 0) current[at] = ap else current.add(ap)
        _aps.value = current.sortedByDescending { it.rssi }
    }
}
