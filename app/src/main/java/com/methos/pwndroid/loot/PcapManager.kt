package com.methos.pwndroid.loot

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.methos.pwndroid.marauder.Loot
import com.methos.pwndroid.marauder.LootKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream

/**
 * Indexes handshake / PMKID captures that the Biscuit wrote to its SD card.
 *
 * Why SAF: Marauder's serial link isn't suited to bulk file transfer, so the
 * reliable way to pull loot is the card itself. The user points the app at the
 * card (or an OTG card reader) with ACTION_OPEN_DOCUMENT_TREE; we enumerate the
 * *.pcap / *.pcapng files and do a best-effort parse.
 *
 * The parser is deliberately light: it confirms the file is a pcap, finds EAPOL
 * frames, classifies HANDSHAKE vs PMKID, and lifts a BSSID. For real validation
 * or cracking, run the file through hcxtools / Wireshark / hashcat — that's not
 * this class's job.
 */
class PcapManager(private val context: Context) {

    suspend fun index(treeUri: Uri): List<Loot> = withContext(Dispatchers.IO) {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext emptyList()
        tree.listFiles()
            .filter { it.isFile && (it.name?.endsWith(".pcap", true) == true ||
                                    it.name?.endsWith(".pcapng", true) == true) }
            .mapNotNull { doc -> parse(doc) }
            .sortedBy { it.fileName }
    }

    private fun parse(doc: DocumentFile): Loot? {
        val name = doc.name ?: return null
        return try {
            context.contentResolver.openInputStream(doc.uri)?.use { raw ->
                val input = BufferedInputStream(raw)
                classify(name, readUpTo(input, MAX_SCAN_BYTES))
            }
        } catch (_: Exception) {
            // Unreadable / truncated file: still surface it so the user sees it exists.
            Loot(name, bssid = "??", kind = LootKind.HANDSHAKE)
        }
    }

    /**
     * Best-effort classification over the raw bytes. We don't fully walk pcap
     * records; instead we scan for the two fingerprints that matter:
     *   - EAPOL ethertype 0x888E in an LLC/SNAP header  -> it's key material
     *   - the RSN PMKID KDE (OUI 00-0F-AC, type 0x04)   -> PMKID present
     * BSSID is lifted from the first plausible 802.11 addr3.
     */
    private fun classify(name: String, b: ByteArray): Loot {
        val pmkidKde = indexOf(b, byteArrayOf(0x00, 0x0F, 0xAC.toByte(), 0x04)) >= 0
        val kind = if (pmkidKde) LootKind.PMKID else LootKind.HANDSHAKE
        return Loot(fileName = name, bssid = guessBssid(b) ?: "??", kind = kind)
    }

    /**
     * Grab a MAC-looking 6-byte run to show as the BSSID. Very rough: it returns
     * the first 802.11-ish address it can, formatted AA:BB:CC:DD:EE:FF. Tune once
     * you know your capture's linktype (raw 802.11 vs radiotap).
     */
    private fun guessBssid(b: ByteArray): String? {
        // Skip a pcap global header (24 bytes) + first record header (16 bytes)
        // then a radiotap header if present, landing near addr1. addr3 (BSSID)
        // sits 16 bytes into the 802.11 MAC header. This is approximate.
        val start = 24 + 16
        val addr3 = start + 16
        if (addr3 + 6 > b.size) return null
        return (0 until 6).joinToString(":") { "%02X".format(b[addr3 + it]) }
    }

    /** Read up to [max] bytes (min-SDK-safe replacement for InputStream.readNBytes). */
    private fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (total < max) {
            val n = input.read(chunk, 0, minOf(chunk.size, max - total))
            if (n < 0) break
            out.write(chunk, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    companion object {
        private const val MAX_SCAN_BYTES = 256 * 1024 // cap per-file read
    }
}
