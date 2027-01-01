package com.methos.pwndroid.serial

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A line-oriented link to the Biscuit. USB-OTG and BLE both implement this, so
 * MarauderClient and the rest of the app don't care which one is in use.
 *
 * Contract:
 *  - [lines] emits one complete text line per received CLI line (no trailing \n).
 *    Errors are surfaced as a line prefixed with "!ERR ".
 *  - [send] appends the newline the Marauder CLI expects.
 */
interface SerialTransport {
    val connected: StateFlow<Boolean>
    val lines: SharedFlow<String>
    fun connect()
    suspend fun send(command: String)
    fun disconnect()
}
