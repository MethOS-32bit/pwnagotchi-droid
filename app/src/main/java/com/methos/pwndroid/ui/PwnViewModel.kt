package com.methos.pwndroid.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.methos.pwndroid.agent.Agent
import com.methos.pwndroid.loot.PcapManager
import com.methos.pwndroid.marauder.Loot
import com.methos.pwndroid.marauder.MarauderClient
import com.methos.pwndroid.serial.RoutingTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Glues Transport -> MarauderClient -> Agent together, plus the loot indexer,
 * and exposes flows to the Compose UI.
 */
class PwnViewModel(private val appContext: Context) : ViewModel() {

    private val transport = RoutingTransport(appContext, viewModelScope)
    private val marauder = MarauderClient(transport, viewModelScope)
    private val agent = Agent(marauder, viewModelScope)
    private val pcap = PcapManager(appContext)

    val connected = transport.connected
    val mode = marauder.mode
    val status = marauder.status
    val accessPoints = marauder.accessPoints
    val running = agent.running
    val epoch = agent.epoch

    val aggressive = MutableStateFlow(false)
    val useBle = MutableStateFlow(false)
    val loot = MutableStateFlow<List<Loot>>(emptyList())

    fun connect() {
        transport.kind = if (useBle.value) RoutingTransport.Kind.BLE else RoutingTransport.Kind.USB
        transport.connect()
    }

    fun setUseBle(on: Boolean) { useBle.value = on }

    fun startAgent() = agent.start()
    fun stopAgent() = agent.stop()

    fun scanOnce() = viewModelScope.launch {
        marauder.scanAps()
        kotlinx.coroutines.delay(6_000)
        marauder.listAps()
        kotlinx.coroutines.delay(500)
        marauder.stop()
    }

    fun setAggressive(on: Boolean) {
        aggressive.value = on
        agent.aggressive = on
    }

    /** Called with the SD-card folder the user picks via ACTION_OPEN_DOCUMENT_TREE. */
    fun indexLoot(treeUri: Uri) = viewModelScope.launch {
        loot.value = pcap.index(treeUri)
    }

    override fun onCleared() {
        agent.stop()
        transport.disconnect()
    }
}
