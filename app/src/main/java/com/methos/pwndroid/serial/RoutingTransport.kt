package com.methos.pwndroid.serial

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Picks the real transport (USB or BLE) at connect time and forwards its flows,
 * so MarauderClient can subscribe once and never care which link is live.
 * Set [kind] (and [bleNameMatch] for BLE) before calling [connect].
 */
class RoutingTransport(
    private val context: Context,
    private val scope: CoroutineScope,
) : SerialTransport {

    enum class Kind { USB, BLE }

    var kind: Kind = Kind.USB
    var bleNameMatch: String = "Marauder"
    var bleAddress: String? = null   // set by the device picker; null = scan by name

    private var delegate: SerialTransport? = null

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 256)
    override val lines: SharedFlow<String> = _lines.asSharedFlow()

    override fun connect() {
        delegate?.disconnect()
        val d: SerialTransport = when (kind) {
            Kind.USB -> SerialService(context, scope)
            Kind.BLE -> BleSerialService(context, scope, bleNameMatch, bleAddress)
        }
        delegate = d
        scope.launch { d.lines.collect { _lines.emit(it) } }
        scope.launch { d.connected.collect { _connected.value = it } }
        d.connect()
    }

    override suspend fun send(command: String) { delegate?.send(command) }

    override fun disconnect() {
        delegate?.disconnect()
        delegate = null
        _connected.value = false
    }
}
