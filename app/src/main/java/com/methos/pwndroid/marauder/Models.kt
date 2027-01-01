package com.methos.pwndroid.marauder

/** A Wi-Fi access point as reported by the Marauder CLI. */
data class AccessPoint(
    val index: Int,
    val ssid: String,
    val bssid: String,
    val channel: Int,
    val rssi: Int,
    val selected: Boolean = false,
)

/** A client station seen associated to / probing for an AP. */
data class Station(
    val index: Int,
    val mac: String,
    val apIndex: Int?,
    val rssi: Int,
)

/** What the device is doing right now. Drives the face expression. */
enum class Mode { IDLE, SCANNING, SNIFFING, ATTACKING, ERROR }

/** A captured credential artifact pulled from the Biscuit's SD card. */
data class Loot(
    val fileName: String,
    val bssid: String,
    val kind: LootKind,
)

enum class LootKind { HANDSHAKE, PMKID }
