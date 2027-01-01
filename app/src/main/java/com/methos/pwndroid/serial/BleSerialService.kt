package com.methos.pwndroid.serial

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Wireless transport over Marauder's BLE serial (Nordic UART Service / NUS).
 * Same contract as the USB [SerialService] — swap it into PwnViewModel and the
 * rest of the app is unchanged.
 *
 * Requires runtime permissions BLUETOOTH_SCAN + BLUETOOTH_CONNECT (API 31+).
 * Request them in the Activity BEFORE calling [connect].
 *
 * It scans for a device whose name contains [nameMatch] (default "Marauder";
 * set to "Biscuit" or your unit's advertised name), connects, enables TX
 * notifications, and chunks writes to the negotiated MTU.
 */
@SuppressLint("MissingPermission")
class BleSerialService(
    private val context: Context,
    private val scope: CoroutineScope,
    private val nameMatch: String = "Marauder",
    private val address: String? = null,   // if set (from the picker), connect directly
) : SerialTransport {

    companion object {
        private val NUS_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private val NUS_RX       = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e") // phone -> device (write)
        private val NUS_TX       = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e") // device -> phone (notify)
        private val CCCD         = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_TIMEOUT_MS = 12_000L
    }

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter get() = btManager.adapter

    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var mtu = 20                    // ATT default payload until negotiated
    private val pending = StringBuilder()   // line reassembly buffer

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 256)
    override val lines: SharedFlow<String> = _lines.asSharedFlow()

    override fun connect() {
        // Picker path: we already know which device — connect straight to it.
        address?.let { addr ->
            val dev = adapter?.getRemoteDevice(addr) ?: run {
                emitError("Bad BLE address."); return
            }
            openGatt(dev)
            return
        }
        // Fallback path: scan for a device whose name matches.
        val scanner = adapter?.bluetoothLeScanner ?: run {
            emitError("Bluetooth off or unavailable."); return
        }
        emitError("scanning for \"$nameMatch\"…")  // informational line for the status bar
        scanner.startScan(scanCallback)
        scope.launch {
            kotlinx.coroutines.delay(SCAN_TIMEOUT_MS)
            if (!_connected.value) {
                scanner.stopScan(scanCallback)
                if (gatt == null) emitError("No \"$nameMatch\" device found over BLE.")
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.device.name ?: result.scanRecord?.deviceName ?: return
            if (!name.contains(nameMatch, ignoreCase = true)) return
            adapter?.bluetoothLeScanner?.stopScan(this)
            openGatt(result.device)
        }
        override fun onScanFailed(errorCode: Int) = emitError("BLE scan failed ($errorCode).")
    }

    private fun openGatt(device: BluetoothDevice) {
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestMtu(247)           // ask for a big MTU; discovery follows onMtuChanged
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _connected.value = false
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            mtu = (newMtu - 3).coerceAtLeast(20)
            g.discoverServices()
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(NUS_SERVICE) ?: run { emitError("NUS service not found."); return }
            rx = svc.getCharacteristic(NUS_RX)
            val tx = svc.getCharacteristic(NUS_TX) ?: run { emitError("NUS TX not found."); return }
            g.setCharacteristicNotification(tx, true)
            tx.getDescriptor(CCCD)?.let { d ->
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
            _connected.value = true
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (ch.uuid != NUS_TX) return
            feed(ch.value ?: return)
        }
    }

    /** Reassemble notification chunks into whole lines. */
    private fun feed(bytes: ByteArray) {
        pending.append(String(bytes, Charsets.UTF_8))
        var idx = pending.indexOf("\n")
        while (idx >= 0) {
            val line = pending.substring(0, idx).trim('\r', ' ')
            if (line.isNotEmpty()) scope.launch { _lines.emit(line) }
            pending.delete(0, idx + 1)
            idx = pending.indexOf("\n")
        }
    }

    override suspend fun send(command: String) = withContext(Dispatchers.IO) {
        val g = gatt; val c = rx
        if (g == null || c == null) { emitError("BLE not connected."); return@withContext }
        val payload = (command + "\n").toByteArray(Charsets.UTF_8)
        var off = 0
        while (off < payload.size) {
            val end = minOf(off + mtu, payload.size)
            c.value = payload.copyOfRange(off, end)
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            g.writeCharacteristic(c)
            off = end
        }
    }

    override fun disconnect() {
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null; rx = null
        _connected.value = false
    }

    private fun emitError(msg: String) { scope.launch { _lines.emit("!ERR $msg") } }
}
