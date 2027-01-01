# pwnagotchi-droid

A Pwnagotchi-style Android front end that drives a **Biscuit Ultra** (ESP32 /
Marauder firmware) over **USB-OTG serial**. The phone is the face and the brain;
the Biscuit does all the radio work (2.4 GHz, plus 5 GHz on C5-based nodes):
scanning, EAPOL handshake / PMKID capture, and targeted deauth.

This is **not** a port of the Python Pwnagotchi. Pwnagotchi instruments
`bettercap` against a Linux monitor-mode interface, which Android can't provide
without root + a patched driver. This app keeps Pwnagotchi's *idea and face* and
talks to hardware that already does the radio work, over its serial CLI.

## Authorized use only
Deauth and handshake capture are for networks you own or have **written
permission** to test. Same basis Pwnagotchi and ESP32 Marauder ship on. The
`deauth` toggle defaults **off**; the agent only listens until you enable it.

## Architecture
```
 transport (USB or BLE)     Marauder CLI          decision loop      Compose UI
   RoutingTransport   ──▶ MarauderClient (parse) ──▶   Agent    ──▶  FaceScreen
   ├ SerialService        AP/STA/Loot objects       scan/sniff/deauth  (the face)
   └ BleSerialService                                                  + loot list
          │
 PcapManager (SD card via SAF) ───────────────────────────────▶ loot list
```
- `serial/SerialTransport.kt` — the link contract (USB and BLE both implement it).
- `serial/SerialService.kt` — USB-OTG / CDC transport.
- `serial/BleSerialService.kt` — BLE transport over Marauder's Nordic UART Service.
- `serial/RoutingTransport.kt` — picks USB or BLE at connect time; forwards flows.
- `marauder/MarauderClient.kt` — typed CLI calls + output parsing into objects.
- `marauder/Models.kt` — `AccessPoint`, `Station`, `Loot`, `Mode`.
- `agent/Agent.kt` — rule-based scan→pick→sniff→(deauth) loop. Swap `chooseTarget`
  for a TF-Lite policy to get the RL flavor.
- `loot/PcapManager.kt` — indexes handshake/PMKID PCAPs off the SD card (SAF).
- `ui/` — `PwnViewModel` wires it together; `FaceScreen` renders face + APs + loot.

### Using BLE instead of USB
Default link is **USB-OTG** (the surest path for the Biscuit). To go wireless,
flip the **link** switch to BLE (it requests BLUETOOTH_SCAN / BLUETOOTH_CONNECT),
then tap **Connect** — it scans and shows a **device picker** so you tap your
Biscuit by name, instead of guessing its advertised name. If the picker finds
nothing, the Biscuit likely doesn't expose a BLE serial (NUS) interface; use USB.

### Loading loot
Tap **Load loot**, pick the Biscuit's SD card (or an OTG card reader) with the
folder picker. `PcapManager` enumerates `*.pcap` / `*.pcapng`, tags each as
HSHAKE or PMKID, and lifts a BSSID. The classifier is best-effort — verify real
captures with hcxtools / Wireshark. The BSSID offset in `guessBssid` assumes a
rough layout; tune it once you know your capture's linktype.

## Build
1. Open the folder in Android Studio (Koala / Ladybug or newer).
2. Let it sync (pulls `usb-serial-for-android` from JitPack).
3. Run on a **physical phone** (USB host/OTG isn't on emulators).
4. Plug in the Biscuit via a USB-C OTG cable and tap **Connect Biscuit**.

## Automatic builds (GitHub Actions)
`.github/workflows/build.yml` builds a debug APK on every push / PR to
`master`/`main`, and on demand from the **Actions** tab (Run workflow).
- Grab the APK from the run's **Artifacts** (`pwnagotchi-droid-debug`).
- Push a tag like `v0.1.0` and it also publishes the APK to a **Release**.
No secrets needed for a debug build; the committed Gradle wrapper pins Gradle 8.9.

## Connection: do I *have* to use USB host mode?
No — USB-OTG is just what this skeleton implements, because it's the most
reliable and it powers the Biscuit off the phone. The Biscuit/Marauder can also
be driven wirelessly, so you have three options:
- **USB-OTG serial (built):** needs a phone with USB host/OTG support (most
  modern Androids have it). If a phone lacks OTG, USB won't work.
- **BLE serial:** Marauder exposes a BLE UART service — untether the phone.
  Add a `BleSerialService` with the same interface as `SerialService` and the
  rest of the app is unchanged.
- **Wi-Fi / web UI:** Marauder can host an AP + web interface; the phone talks
  HTTP. Downside: it occupies the phone's Wi-Fi radio.

## Can I use it with the *stock* Biscuit firmware?
Usually **yes, no reflash** — *if* your unit's firmware exposes the Marauder
serial CLI / headless mode. The Biscuit Ultra ships on Marauder-based firmware,
so in most cases the app just talks to what's already on the device.
- **Check:** connect a serial terminal at 115200 and send `scanap` then
  `list -a`. If you get an AP list back, you're good — the app drives it as-is.
- If serial/CLI is disabled in your build, flash a Marauder build with headless
  mode enabled. Nothing about this app requires custom firmware.

### Pulling the loot off the device
Two data paths, and they're different:
- **Live control + lists** (scan results, AP/STA): over serial — handled here.
- **Captured handshake / PMKID PCAPs:** Marauder writes these to the **SD card**.
  Serial isn't good at bulk file transfer, so the reliable way to "pull the
  stuff off" is the **SD card** — swap it into the phone, or use a USB OTG card
  reader. `PcapManager` (roadmap) indexes those files into a loot list.
  Treat serial file-pull as a nice-to-have that depends on your firmware build.

## Protocol: the Biscuit BLE/serial line protocol
Per the Biscuit-Wiki GATT + Commands reference, the device speaks text lines
`TYPE:SUBTYPE:PAYLOAD\n`. `MarauderClient` now implements this:
- send   `CMD:scanap:` / `CMD:stopscan:` / `CMD:sniffpwn:` /
  `CMD:attack:type=deauth,mode=targeted,targets=<bssid>`
- receive `DATA:AP:SSID,BSSID,Channel,RSSI,Security`, `STATUS:1:Ready` (done),
  `STATUS:6` (scan complete), `RSP:…`, `ERROR:…`
- BLE service `4fafc201-…914b`, command char `…26a8`, response notify `…26a9`.

## Legacy note: the old Marauder CLI dialect
Marauder's command wording and serial output differ between firmware builds
(v8, C5, etc). Before trusting the parser:
1. Connect a serial terminal to the Biscuit at 115200 baud.
2. Run `scanap`, `list -a`, `stopscan`, `select -a 0`, `sniffpwn`, `attack -t deauth`.
3. Adjust `MarauderClient.tryParseAp` (manual tokenizer, no regex) to the real output.

## Roadmap / next steps
- Station parsing + client-targeted deauth (parse it the same manual way).
- Deepen `PcapManager`: full pcap record walk, reliable BSSID, dedupe by AP.
- Channel hopping / 5 GHz handling for C5 nodes.
- Persist sessions; port the A2C model to TF-Lite if you want real RL.
- Wi-Fi web-UI control path as a third transport.

Done: USB-OTG + BLE transports, loot indexing from SD, CI builds.

Upstream Pwnagotchi is GPL-3.0 (evilsocket/pwnagotchi). Keep your license
compatible if you reuse upstream assets (the face set, etc).
