package com.methos.pwndroid.serial

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Owns the USB-OTG serial link to the Biscuit Ultra (ESP32 / Marauder, USB CDC).
 *
 * Exposes:
 *  - [lines]      a hot stream of complete text lines received from the device
 *  - [connected]  connection state for the UI
 *
 * Writing is done with [send]. The Marauder CLI is line-oriented, so we append '\n'.
 *
 * Connect a device you own. Deauth / sniff commands sent through this link are for
 * networks you own or have written authorization to test.
 */
class SerialService(
    private val context: Context,
    private val scope: CoroutineScope,
    private val baudRate: Int = 115200,
) : SerialTransport {
    companion object {
        private const val ACTION_USB_PERMISSION = "com.methos.pwndroid.USB_PERMISSION"
        private const val READ_TIMEOUT_MS = 200
        private const val WRITE_TIMEOUT_MS = 2000
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private var port: UsbSerialPort? = null

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 256)
    override val lines: SharedFlow<String> = _lines.asSharedFlow()

    /** Find the first USB serial device and request permission, then open it. */
    override fun connect() {
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager).firstOrNull()
            ?: run { emitError("No USB serial device found. Is the Biscuit plugged in via OTG?"); return }
        val device = driver.device

        if (usbManager.hasPermission(device)) {
            open(device)
        } else {
            val flags = PendingIntent.FLAG_MUTABLE
            val intent = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_USB_PERMISSION), flags
            )
            context.registerReceiver(permissionReceiver, IntentFilter(ACTION_USB_PERMISSION))
            usbManager.requestPermission(device, intent)
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != ACTION_USB_PERMISSION) return
            val device: UsbDevice? = i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            val granted = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            context.unregisterReceiver(this)
            if (granted && device != null) open(device)
            else emitError("USB permission denied.")
        }
    }

    private fun open(device: UsbDevice) {
        val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: run {
            emitError("Device found but no driver matched."); return
        }
        val connection = usbManager.openDevice(device) ?: run {
            emitError("Could not open USB device."); return
        }
        try {
            val p = driver.ports.first()
            p.open(connection)
            p.setParameters(baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            p.dtr = true
            p.rts = true
            port = p
            _connected.value = true
            startReadLoop()
        } catch (e: IOException) {
            emitError("Open failed: ${e.message}")
        }
    }

    private fun startReadLoop() = scope.launch(Dispatchers.IO) {
        val buffer = ByteArray(4096)
        val pending = StringBuilder()
        while (isActive && port != null) {
            val p = port ?: break
            try {
                val n = p.read(buffer, READ_TIMEOUT_MS)
                if (n > 0) {
                    pending.append(String(buffer, 0, n, Charsets.UTF_8))
                    // Split on newlines, emit complete lines, keep the remainder.
                    var idx = pending.indexOf("\n")
                    while (idx >= 0) {
                        val line = pending.substring(0, idx).trim('\r', ' ')
                        if (line.isNotEmpty()) _lines.emit(line)
                        pending.delete(0, idx + 1)
                        idx = pending.indexOf("\n")
                    }
                }
            } catch (e: IOException) {
                emitError("Read error: ${e.message}")
                break
            }
        }
    }

    /** Send one CLI command (newline is appended). */
    override suspend fun send(command: String) = withContext(Dispatchers.IO) {
        val p = port ?: run { emitError("Not connected."); return@withContext }
        try {
            p.write((command + "\n").toByteArray(Charsets.UTF_8), WRITE_TIMEOUT_MS)
        } catch (e: IOException) {
            emitError("Write error: ${e.message}")
        }
    }

    override fun disconnect() {
        try { port?.close() } catch (_: IOException) {}
        port = null
        _connected.value = false
    }

    private fun emitError(msg: String) {
        scope.launch { _lines.emit("!ERR $msg") }
    }
}
