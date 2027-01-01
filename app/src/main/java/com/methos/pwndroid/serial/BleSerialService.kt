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
import android.os.Build
import android.util.Log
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
 * Reports progress through [lines] as "!STATUS …" so the UI shows what's
 * happening, and on failure lists the services the device DOES expose so we can
 * adapt if the Biscuit uses non-NUS UUIDs.
 *
 * Uses the API-33+ GATT calls on new Android (this matters on Android 13+,
 * where the old value-setter calls are unreliable) and the legacy calls below.
 */
@SuppressLint("MissingPermission")
class BleSerialService(
    private val context: Context,
    private val scope: CoroutineScope,
    private val nameMatch: String = "Marauder",
    private val address: String? = null,
) : SerialTransport {

    companion object {
        private const val TAG = "BleSerial"
        private val NUS_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private val NUS_RX       = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        private val NUS_TX       = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CCCD         = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_TIMEOUT_MS = 12_000L
    }

    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter get() = btManager.adapter

    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null   // we WRITE here
    private var txUuid: UUID? = null                       // we get NOTIFYs from here
    private var mtu = 20
    private val pending = StringBuilder()

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 256)
    override val lines: SharedFlow<String> = _lines.asSharedFlow()

    override fun connect() {
        address?.let { addr ->
            val dev = adapter?.getRemoteDevice(addr) ?: run { emitError("Bad BLE address."); return }
            status("connecting to ${dev.name ?: addr} …")
            openGatt(dev)
            return
        }
        val scanner = adapter?.bluetoothLeScanner ?: run { emitError("Bluetooth off or unavailable."); return }
        status("scanning for \"$nameMatch\" …")
        scanner.startScan(scanCallback)
        scope.launch {
            kotlinx.coroutines.delay(SCAN_TIMEOUT_MS)
            if (!_connected.value && gatt == null) {
                scanner.stopScan(scanCallback)
                emitError("No \"$nameMatch\" device found over BLE.")
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.device.name ?: result.scanRecord?.deviceName ?: return
            if (!name.contains(nameMatch, ignoreCase = true)) return
            adapter?.bluetoothLeScanner?.stopScan(this)
            status("connecting to $name …")
            openGatt(result.device)
        }
        override fun onScanFailed(errorCode: Int) = emitError("BLE scan failed ($errorCode).")
    }

    private fun openGatt(device: BluetoothDevice) {
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            Log.d(TAG, "connState st=$st new=$newState")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    status("connected, negotiating …")
                    g.requestMtu(247)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _connected.value = false
                    if (st != BluetoothGatt.GATT_SUCCESS)
                        emitError("BLE disconnected (status $st).")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, st: Int) {
            mtu = (newMtu - 3).coerceAtLeast(20)
            status("discovering services …")
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            // Log every characteristic + properties so we can see the real layout.
            for (s in g.services) for (c in s.characteristics) {
                Log.d(TAG, "svc ${s.uuid} char ${c.uuid} props=${props(c.properties)}")
            }

            // Prefer the proper Nordic UART pair if present.
            var write = g.getService(NUS_SERVICE)?.getCharacteristic(NUS_RX)
            var notify = g.getService(NUS_SERVICE)?.getCharacteristic(NUS_TX)

            // Otherwise auto-detect: a writable char + a notify/indicate char,
            // preferring custom (128-bit) services over standard 0000xxxx ones.
            if (write == null || notify == null) {
                val chars = g.services
                    .sortedByDescending { isCustom(it.uuid) }
                    .flatMap { it.characteristics }
                write = chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                }
                notify = chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }
            }

            if (write == null || notify == null) {
                val dump = g.services.joinToString(" | ") { s ->
                    s.uuid.toString().take(8) + "→" +
                    s.characteristics.joinToString(",") { it.uuid.toString().take(8) + props(it.properties) }
                }
                Log.w(TAG, "No serial pair. $dump")
                emitError("No BLE serial pair found. Layout: $dump. Likely USB-only — use the USB link.")
                return
            }

            rx = write
            txUuid = notify.uuid
            g.setCharacteristicNotification(notify, true)
            val d = notify.getDescriptor(CCCD)
            if (d != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
                }
            }
            _connected.value = true
            status("ready (w:${write.uuid.toString().take(8)} n:${notify.uuid.toString().take(8)})")
        }

        // API 33+ delivers notifications here (value passed in).
        override fun onCharacteristicChanged(
            g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray
        ) { if (ch.uuid == txUuid) feed(value) }

        // Legacy delivery (pre-33).
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && ch.uuid == txUuid) feed(ch.value ?: return)
        }
    }

    /** True for a vendor 128-bit UUID (not a standard 0000xxxx-…-5f9b34fb one). */
    private fun isCustom(u: UUID): Boolean =
        !u.toString().endsWith("0000-1000-8000-00805f9b34fb")

    /** Short property string like "WNi" (Write/Notify/indicate) for logging. */
    private fun props(p: Int): String {
        val sb = StringBuilder("[")
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) sb.append("R")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) sb.append("W")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) sb.append("w")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) sb.append("N")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) sb.append("I")
        return sb.append("]").toString()
    }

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
            val chunk = payload.copyOfRange(off, end)
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            } else {
                @Suppress("DEPRECATION")
                run {
                    c.value = chunk
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    g.writeCharacteristic(c)
                }
            }
            off = end
        }
    }

    override fun disconnect() {
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null; rx = null
        _connected.value = false
    }

    private fun status(msg: String) { scope.launch { _lines.emit("!STATUS $msg") } }
    private fun emitError(msg: String) { scope.launch { _lines.emit("!ERR $msg") } }
}
