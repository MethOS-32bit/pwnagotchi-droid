package com.methos.pwndroid.agent

import com.methos.pwndroid.marauder.AccessPoint
import com.methos.pwndroid.marauder.MarauderClient
import com.methos.pwndroid.marauder.Mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The "brain". Pwnagotchi uses reinforcement learning; this is the honest
 * starting point: a simple rule-based loop that scans, picks the strongest
 * unvisited AP, sniffs, and (optionally) deauths to provoke a handshake.
 *
 * Swap [chooseTarget] for a TF-Lite policy later if you want the RL flavor —
 * the loop structure stays the same.
 *
 * [aggressive] gates deauth. Default OFF: the agent only listens. Turn it on
 * only for networks you are authorized to test.
 */
class Agent(
    private val marauder: MarauderClient,
    private val scope: CoroutineScope,
    var aggressive: Boolean = false,
) {
    private val visited = mutableSetOf<String>() // bssids we've worked this session

    /** When set (user tapped an AP), the loop focuses this BSSID instead of roaming. */
    var focusBssid: String? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _epoch = MutableStateFlow(0)
    val epoch: StateFlow<Int> = _epoch.asStateFlow()

    private var job: Job? = null

    @Synchronized
    fun start() {
        if (job?.isActive == true) return   // already running; ignore double-tap
        _running.value = true
        job = scope.launch { loop() }
    }

    @Synchronized
    fun stop() {
        _running.value = false
        job?.cancel()
        job = null
        scope.launch { marauder.stop() }
    }

    private suspend fun loop() {
        while (scope.isActive && _running.value) {
            _epoch.value += 1

            marauder.scanAps()
            delay(SCAN_MS)
            marauder.stop()

            val target = chooseTarget(marauder.accessPoints.value)
            if (target == null) {
                delay(IDLE_MS)
                continue
            }

            // Single radio: can't deauth and listen at once. So deauth in a
            // SHORT burst, stop it, THEN monitor for the reconnect handshake.
            if (aggressive) {
                marauder.deauth(target)
                delay(DEAUTH_BURST_MS)
                marauder.stop()
            }
            marauder.monitor()
            delay(CAPTURE_MS)
            marauder.stop()

            visited += target.bssid
        }
        marauder.stop()
    }

    /**
     * If the user pinned a target, always work it; otherwise the strongest AP we
     * haven't worked yet this session. (Replace with a model for real RL.)
     */
    private fun chooseTarget(aps: List<AccessPoint>): AccessPoint? {
        // Pinned AP wins IF it's currently visible; if it's dropped out of range,
        // fall back to roaming so the loop keeps working instead of spinning.
        focusBssid?.let { f -> aps.firstOrNull { it.bssid == f }?.let { return it } }
        return aps.filter { it.bssid !in visited && it.bssid.isNotBlank() }
            .maxByOrNull { it.rssi }
    }

    companion object {
        private const val SCAN_MS = 5_000L
        private const val DEAUTH_BURST_MS = 3_000L  // short deauth, then release the radio
        private const val CAPTURE_MS = 12_000L      // listen window for the reconnect handshake
        private const val IDLE_MS = 4_000L
    }
}
