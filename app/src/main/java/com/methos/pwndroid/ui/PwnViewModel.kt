package com.methos.pwndroid.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.methos.pwndroid.agent.Agent
import com.methos.pwndroid.loot.PcapManager
import com.methos.pwndroid.marauder.Loot
import com.methos.pwndroid.marauder.MarauderClient
import com.methos.pwndroid.serial.BleScanner
import com.methos.pwndroid.serial.RoutingTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Glues Transport -> MarauderClient -> Agent + loot indexer, and exposes flows
 * to the Compose UI. Default link is USB-OTG; BLE goes through a device picker.
 */
class PwnViewModel(private val appContext: Context) : ViewModel() {

    private val transport = RoutingTransport(appContext, viewModelScope)
    private val marauder = MarauderClient(transport, viewModelScope)
    private val agent = Agent(marauder, viewModelScope)
    private val pcap = PcapManager(appContext)
    private val bleScanner = BleScanner(appContext, viewModelScope)

    val connected = transport.connected
    val mode = marauder.mode
    val status = marauder.status
    val accessPoints = marauder.accessPoints
    val running = agent.running
    val epoch = agent.epoch
    val console = marauder.console
    val eapol = marauder.eapol
    val friends = marauder.friends

    val aggressive = MutableStateFlow(false)
    val useBle = MutableStateFlow(false)
    val loot = MutableStateFlow<List<Loot>>(emptyList())
    val selectedBssid = MutableStateFlow<String?>(null)

    // Device picker state
    val bleDevices = MutableStateFlow<List<BleScanner.Found>>(emptyList())
    val showPicker = MutableStateFlow(false)
    val scanningBle = MutableStateFlow(false)

    // Display stats
    val tick = MutableStateFlow(0)              // drives face animation + uptime
    val connectedSince = MutableStateFlow(0L)   // epoch millis, 0 = not connected

    init {
        // 1 Hz ticker for the face + uptime clock.
        viewModelScope.launch {
            while (true) { delay(1000); tick.value += 1 }
        }
        // Stamp uptime start when the link comes up.
        viewModelScope.launch {
            connected.collect { up -> connectedSince.value = if (up) System.currentTimeMillis() else 0L }
        }
    }

    fun setUseBle(on: Boolean) { useBle.value = on }

    /** Connect button. USB connects directly; BLE opens the scan/picker. */
    fun onConnect() {
        if (useBle.value) startBleScan()
        else { transport.kind = RoutingTransport.Kind.USB; transport.connect() }
    }

    private fun startBleScan() {
        bleDevices.value = emptyList()
        scanningBle.value = true
        showPicker.value = true
        bleScanner.start(durationMs = 8_000) { list -> bleDevices.value = list }
        viewModelScope.launch { delay(8_200); scanningBle.value = false }
    }

    /** User tapped a device in the picker. */
    fun pickBleDevice(address: String) {
        bleScanner.stop()
        showPicker.value = false
        transport.kind = RoutingTransport.Kind.BLE
        transport.bleAddress = address
        transport.connect()
    }

    fun dismissPicker() { bleScanner.stop(); scanningBle.value = false; showPicker.value = false }

    fun startAgent() = agent.start()
    fun stopAgent() = agent.stop()

    fun scanOnce() = viewModelScope.launch {
        marauder.scanAps()
        delay(8_000)
        marauder.stop()
    }

    fun setAggressive(on: Boolean) {
        aggressive.value = on
        agent.aggressive = on
    }

    /** Tap an AP to pin it as the target; tap again to clear. */
    fun selectAp(bssid: String) {
        val next = if (selectedBssid.value == bssid) null else bssid
        selectedBssid.value = next
        agent.focusBssid = next
    }

    /** Deauth just the pinned AP (authorized targets only; gated by the toggle). */
    fun deauthSelected() = viewModelScope.launch {
        if (!aggressive.value) return@launch
        val b = selectedBssid.value ?: return@launch
        accessPoints.value.firstOrNull { it.bssid == b }?.let { marauder.deauth(it) }
    }

    fun indexLoot(treeUri: Uri) = viewModelScope.launch {
        loot.value = pcap.index(treeUri)
    }

    /** Send a raw command the user typed in the console box. */
    fun sendCommand(text: String) = viewModelScope.launch { marauder.sendRaw(text) }

    /** Write the whole console log to the file the user picked. */
    fun exportConsole(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            appContext.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(console.value.joinToString("\n").toByteArray())
            }
        }
    }

    override fun onCleared() {
        agent.stop()
        bleScanner.stop()
        transport.disconnect()
    }
}
