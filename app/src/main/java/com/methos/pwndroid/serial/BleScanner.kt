package com.methos.pwndroid.serial

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Discovers nearby BLE devices so the user can pick their Biscuit, instead of us
 * guessing its advertised name. Collects named devices, dedupes by address, and
 * reports the running list. Requires BLUETOOTH_SCAN granted before [start].
 */
@SuppressLint("MissingPermission")
class BleScanner(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    data class Found(val name: String, val address: String, val rssi: Int)

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val found = linkedMapOf<String, Found>()
    private var cb: ScanCallback? = null

    /** Scan for [durationMs]; [onUpdate] fires as the list grows and once at the end. */
    fun start(durationMs: Long = 8_000, onUpdate: (List<Found>) -> Unit) {
        val scanner = btManager.adapter?.bluetoothLeScanner ?: run { onUpdate(emptyList()); return }
        found.clear()
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName ?: return
                if (name.isBlank()) return
                found[result.device.address] = Found(name, result.device.address, result.rssi)
                onUpdate(found.values.sortedByDescending { it.rssi })
            }
        }
        cb = callback
        scanner.startScan(callback)
        scope.launch {
            delay(durationMs)
            stop()
            onUpdate(found.values.sortedByDescending { it.rssi })
        }
    }

    fun stop() {
        cb?.let { btManager.adapter?.bluetoothLeScanner?.stopScan(it) }
        cb = null
    }
}
