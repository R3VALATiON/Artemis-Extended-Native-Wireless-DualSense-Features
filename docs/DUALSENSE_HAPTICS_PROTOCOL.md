# DualSense haptics and audio on Android: how this app does it

Status: implementation reference for this repository (branch `wp-n1-traffic`). Every constant, offset and report layout below was read from the code in this tree. Where something is proven only on one phone, only in a unit test, or not proven at all, that is said in the text. Nothing here is copied from a Sony specification: Sony does not publish this protocol, and the layouts are the community's reverse-engineered conventions plus this app's own experiments.

## 1. Scope, sources and licences

The app is the **Artemis DS Personal Test / Artemis Extended Android fork** and is distributed under **GPL-3.0** (`LICENSES/README.md:3-6`). Two things are separate:

| Component | Licence | Where |
| --- | --- | --- |
| This Android app, including all DualSense code discussed here | GPL-3.0 | `LICENSE.txt`, `LICENSES/GPL-3.0.txt` |
| Chiaki-NG (`libchiaki`, Remote Play only) | AGPL-3.0-only with OpenSSL exception; fetched at build time, not vendored | `LICENSES/README.md:14,22-39`, `third-party/chiaki-ng/` |
| libcurl (patched, used by Chiaki-NG) | curl licence (MIT-like) | `LICENSES/curl-COPYING.txt` |
| Opus, zlib and other build dependencies | their own upstream licences | source trees / `LICENSES/README.md:16` |

The DualSense transport work is not vendored from any of those. The Bluetooth report framing follows public community research, mainly [SAxense](https://github.com/egormanga/SAxense) (original public Bluetooth haptic PCM research) and [awalol/dualsense-bt-haptics](https://github.com/awalol/dualsense-bt-haptics) (MIT). The haptics/audio documentation proposal for this project records the same provenance and says no SAxense source was copied (`artemis-context/research/open-haptics.md:10,233-247`); the README credits list is at `README.md:86-103`. If you reuse this document, keep those credits and check the upstream licences of anything you copy from them.

The wired adapter firmware protocol (section 4) is derived from [awalol/DS5Dongle](https://github.com/awalol/DS5Dongle) (MIT) through [SundayMoments/DS5_Bridge](https://github.com/SundayMoments/DS5_Bridge) (`README.md:98`, `DualSenseBridgeCompanion.kt:22-25`).

## 2. The three transports at a glance

| Transport | What it gives you | Android API used | Status |
| --- | --- | --- | --- |
| **Wired USB** (section 3) | Classic rumble, adaptive-trigger effects, LEDs, mute LED, audio route control; **4-channel 48 kHz** speaker + haptic PCM over isochronous USB | Public `UsbManager` / `UsbDeviceConnection`; kernel `usbfs` ioctls for ISO | The public reference path |
| **DS5_Bridge / Pico USB adapter** (section 4) | Full-band haptic envelope at 3 kHz stereo, triggers, played by the adapter firmware over its own Bluetooth link to the pad | Public USB vendor control/bulk transfers | Owner-confirmed smooth haptics and trigger ACKs (`README.md:50`) |
| **Direct Bluetooth** (section 5) | Classic motors + trigger effects via `0x31` state; **3 kHz stereo s8 haptics** with optional Opus speaker via `0x33`/`0x35` | Hidden `BluetoothHidHost` proxy + LSPosed HiddenApiBypass | Experimental; proven on limited devices only |
| External USB-Bluetooth HCI dongle | The app drives its own HCI/L2CAP/HIDP stack over a USB dongle | Public USB + own Bluetooth stack (`DualSenseBridge.kt`, `HciUsbController.kt`) | Supported (experimental), outside this document |

A fourth number matters: **the native waveform does not come from the game's ordinary audio in this app.** A matched Apollo Extended host sends the controller's 4-channel PCM stream over the Moonlight control channel; Android only plays what it receives (`docs/RAJ_DUALSENSE_FORK.md`, "What changed"). See section 8.

## 3. Wired USB: the public-API reference

### 3.1 Device identity and ownership

`DualSenseWiredOutput.kt` (`app/src/main/java/com/limelight/dualsense/usb/DualSenseWiredOutput.kt:28-30`) matches Sony devices with:

```kotlin
private const val SONY_VENDOR_ID = 0x054c
private val PRODUCT_IDS = setOf(0x0ce6, 0x0df2)   // DualSense, DualSense Edge
```

The same IDs appear in `DualSenseRumbleProtocol.kt:12-13` (`PRODUCT_DUALSENSE = 0x0ce6`, `PRODUCT_DUALSENSE_EDGE = 0x0df2`) and `DualSenseController.java:40-43`.

The app has two ways to talk to a wired pad:

1. **Exclusive raw driver** — `DualSenseController` claims the HID interface and owns both the interrupt IN and interrupt OUT endpoints (`DualSenseController.java:87-131`). When it is running it records itself in `activeController`; `getActiveDevice()` returns its `UsbDevice` (`DualSenseController.java:45-59,128-139`). Output reports are then written by `sendActiveReport()` → `connection.bulkTransfer(outputEndpoint, report, report.length, 100)` (`DualSenseController.java:259-267`), i.e. one interrupt OUT transfer per 63-byte report. This is why `DualSenseWiredOutput.send()` first calls `DualSenseController.sendActiveReport(report)` and returns if it succeeded (`DualSenseWiredOutput.kt:333-342`).
2. **Control transfers only** — when the app's raw driver is not running (for example a settings or LED test), `DualSenseWiredOutput` opens the device itself, claims the HID interface, and uses `SET_REPORT` / `GET_REPORT` control transfers (`DualSenseWiredOutput.kt:353-410,462-476`). It claims the interface only for the short transfer and releases it again, because Android's `usbhid` owns HID input.

**Multiple controllers.** `DualSenseUsbRouteSelector.pick()` prefers the candidate that is a DualSense *and* whose `deviceName` equals the active raw driver's device; otherwise the first DualSense; otherwise `null` (`DualSenseUsbRouteSelector.kt:25-37`, `DualSenseWiredOutput.kt:452-456`). `UsbManager.deviceList` order is not stable and is not a valid way to identify "the pad the user is holding" (`DualSenseUsbRouteSelector.kt:4-11`).

### 3.2 HID reports on USB

The output report is the **classic DualSense HID feedback report, ID `0x02`**. This app builds it as 63 bytes *including* the report-ID byte (`DualSenseWiredOutput.kt:413-445`):

| Byte | Field | Notes |
| --- | --- | --- |
| 0 | Report ID `0x02` | Only in the in-memory/raw report; see transfer details |
| 1 | Feature flags 0 | `validFlag0(0xFC, compatibleRumbleActive, improvedRumble)` |
| 2 | `0x15` | "Enable" marker used by every builder here |
| 3, 4 | Right motor, left motor | 0–255; only active when compatible rumble is selected |
| 5–8 | Audio volumes / routing | Jack present: `7f 00 40 00`; no jack: `00 ff 40 ff` |
| 9 | Mic mute LED | 1 = muted |
| 10 | (unused) | |
| 11–21 | Right trigger effect | 11 bytes, type + 10 data |
| 22–32 | Left trigger effect | 11 bytes |
| 33–38 | (unused) | |
| 39 | Feature flags 2 / lightbar | `validFlag2(0x03, compatibleRumbleActive, improvedRumble)` |
| 40–41 | (unused) | |
| 42 | Lightbar control | `0x02` |
| 43 | Lightbar setup | `0x00` |
| 44 | Player LEDs | `(mask & 0x1f) \| 0x20` |
| 45–47 | Red, green, blue | 0–255 |

Two transfer forms:

- **Interrupt OUT (raw driver):** send the 63-byte array as-is (`DualSenseWiredOutput.kt:334-340`, `DualSenseController.java:264-267`). The first byte is the report ID.
- **Class `SET_REPORT` control transfer (no raw driver):** `bmRequestType = 0x21` (OUT, class, interface), `bRequest = 0x09`, `wValue = (0x02 << 8) | 0x02` (report type 2 = output, report ID 2), `wIndex = interface id`; the data stage is `report[1..62]`, **62 bytes without the report ID** (`DualSenseWiredOutput.kt:386-395`). `DualSenseBridgeCompanion` follows the same rule for portable firmware: TinyUSB and the Windows HID stack strip the report ID here, so sending it again shifts every field by one byte (comment at `DualSenseWiredOutput.kt:386-390`).

**Reading the firmware "update version".** The improved-rumble decision needs feature report `0x20`: `GET_REPORT` control transfer with `bmRequestType = 0xA1` (IN, class, interface), `bRequest = 0x01`, `wValue = (0x03 << 8) | 0x20`, 64-byte buffer (`DualSenseWiredOutput.kt:462-476`; also done by the raw driver, `DualSenseController.java:131`). Bytes 44–45 little-endian are the feature version.

**Classic rumble mode selection** (`DualSenseRumbleProtocol.kt:21-41`):

- `supportsImprovedRumble(productId, updateVersion)` = `productId == 0x0df2 || updateVersion == 0 || updateVersion >= 0x0224`.
- `validFlag0(base, active, improved)`: flags = `base & 0xFC`; if `active` set `0x02` (HAPTICS_SELECT); if `!improved` set `0x01` (COMPATIBLE_VIBRATION).
- `validFlag2(base, active, improved)`: flags = `base & ~0x04`; if `active && improved` set `0x04` (COMPATIBLE_VIBRATION2).

The effect is "only one rumble mode at a time": classic motor values are forwarded while a traditional rumble command is non-zero; a zero-motor update restores the pure native HD haptics selection (`DualSenseWiredOutput.kt:419-437`).

### 3.3 Trigger effects, LEDs and audio routing

`setAdaptiveTriggerEffects()` converts host trigger modes into 11-byte effects (`DualSenseWiredOutput.kt:276-316`). Two examples actually implemented:

- Resistance-like mode 1: effect type `0x01`, strength at data byte 2 (inside the 11-byte block), computed as `strengthPercent * 255 / 100`.
- Vibration-like mode 2: effect type `0x27`, `[1] = 0xff`, `[2] = 0x03`, `[3] = amplitude | (amplitude << 3)` with `amplitude = max(1, percent * 7 / 100)`, `[4] = 0x40`, `[5] = 0x04`.

The same effect bytes are copied unchanged into USB offset 11 (right) / 22 (left) (`DualSenseWiredOutput.kt:434-435,447-450`) and into the Bluetooth `0x31` state report (section 5.3). Trigger effects are **not** sent as separate command reports: they are part of the merged controller state.

**Audio route wake.** Native USB audio needs the controller's audio path enabled via HID before the isochronous stream is heard. `sendAudioRouteSequence(jack)` sends three classic `0x02` reports (`DualSenseWiredOutput.kt:206-259`):

1. `[1] = 0xf3, [2] = 0x15, [5] = 0xff`; headset: `[6] = 0, [8] = 0`; speaker: `[6] = 0xff, [7] = 0x40, [8] = 0x30`. (Sent twice, 40 ms apart, in the speaker case.)
2. `[1] = 0xe0, [2] = 0x15, [5] = 0x7f`; headset: `[6] = 0, [8] = 0`; speaker: `[6] = 0xff, [7] = 0x40, [8] = 0x30`.
3. `[1] = 0xf3, [2] = 0x14, [5] = 0xff, [39] = 0x03, [42] = 0x02, [44] = 0x24`, 35 ms gaps. The `0x14` form keeps lightbar/player validity but plays the "music rumble" role (`DualSenseWiredOutput.kt:242-249`).

After a `SET_REPORT` control transfer the app claims the interface first; the comment records that Android's `usbhid` rejects class requests with `EBUSY` until then (`DualSenseWiredOutput.kt:367-370`). While the native audio route is active, a "music rumble wake" report (`[2] = 0x14`) follows every merged HID output because LED and trigger updates can otherwise leave the DSP path asleep (`DualSenseWiredOutput.kt:260-269,336-340`). This sequence was carried over from community tools (comment references PS5CTBRO); treat it as empirically derived, not as a documented contract.

`DualSenseAudioBridge.sendAudioWakeReport()` has its own variant for the `haptics_only` case (`[1] = 0x00`) and writes through `DualSenseController.sendActiveReport()` if possible, else a class `SET_REPORT` control transfer to the HID interface (`DualSenseAudioBridge.kt:429-466`).

### 3.4 Native 4-channel, 48 kHz USB audio (isochronous)

This is where true HD haptics differ from basic rumble. USB Audio Class streaming interface **subclass `0x02`**, alternate setting ≠ 0, isochronous OUT endpoint with the largest `maxPacketSize` (`DualSenseAudioBridge.kt:34,374-396,417-427`). The audio format is fixed by the host protocol and the code:

- sample rate **48 000 Hz**, 4 channels, signed 16-bit little-endian interleaved;
- channels 1/2 = controller speaker or headset (the two are exclusive);
- channels 3/4 = left/right haptic actuators;
- 1 ms USB frame = 48 × 4 × 2 = **384 bytes**; one 10 ms source frame = 3 840 bytes.

`UsbManager` / `UsbDeviceConnection` only expose control and bulk transfers, so the app cannot submit isochronous URBs through the Java API. It obtains the fd of a public `UsbDeviceConnection`, then drives Linux `usbfs` from native code (`dualsense_iso.cpp`, `app/src/main/jni/moonlight-core/dualsense_iso.cpp`):

| Item | Value | Code |
| --- | --- | --- |
| Per-USB-frame payload | 384 bytes | `dualsense_iso.cpp:22` |
| Iso packets per URB | 6 | `dualsense_iso.cpp:23` |
| Concurrent URBs | 4 | `dualsense_iso.cpp:24` |
| Start buffer (queued before first submit) | 12 frames = 4 608 bytes | `dualsense_iso.cpp:26` |
| Max PCM queue | 48 frames = 18 432 bytes | `dualsense_iso.cpp:27` |
| URB type | `USBDEVFS_URB_TYPE_ISO`, flag `USBDEVFS_URB_ISO_ASAP` | `dualsense_iso.cpp:98-100` |
| Interface select | `USBDEVFS_SETINTERFACE` ioctl | `dualsense_iso.cpp:206` |
| Completion | `USBDEVFS_REAPURBNDELAY` + `USBDEVFS_SUBMITURB` loop | `dualsense_iso.cpp:146-156` |

`DualSenseIsoNative.start(fd, interfaceNumber, alternateSetting, endpoint)` is the JNI entry (`DualSenseAudioBridge.kt:398-405,668-669`). After `SETINTERFACE` the app calls `DualSenseWiredOutput.reactivateNativeAudioRoute()` because the interface change can reset the pad's audio engine (`DualSenseAudioBridge.kt:409-412`). The ISO clock is kept alive for the whole time a wired controller is attached, even between audio packets and stream sessions (`DualSenseAudioBridge.kt:474-478`). Short `haptics_only` bursts send silence on channels 1/2 but leave channels 3/4 untouched.

The JNI code also resamples the speaker pair from the 512-source-frame report grid to the pad's 480-frame Opus frame (`dualsense_iso.cpp:63-79`) and encodes it with Opus (48 kHz stereo, 160 kbps CBR, complexity 0, 10 ms frames, `dualsense_iso.cpp:48-60`). That encoder is shared with the Bluetooth speaker path.

**Evidence status.** Code and host protocol are consistent; the README still lists hardware confirmation of the audio-bridge fixes as pending for some routes (`README.md:69`). The public parts (`UsbManager`, `UsbDeviceConnection`, HID class requests) work without hidden Android APIs; the ISO part relies on the Linux kernel's `usbfs` interface through the fd, which is not an Android SDK API but also not reflection into a hidden framework class.

## 4. Wired `DS5_Bridge`-style USB adapters (vendor bulk protocol)

`DualSenseBridgeCompanion.kt` (`app/src/main/java/com/limelight/dualsense/DualSenseBridgeCompanion.kt`, 462 lines) implements the companion protocol of DS5_Bridge/Pico adapters (hardware reference: SundayMoments/DS5_Bridge, derived from awalol/DS5Dongle). The pad is **not** opened directly: the adapter is a Sony-VID/PID USB device with a vendor-specific interface and a bulk OUT endpoint; the adapter firmware talks to the pad over its own Bluetooth link and runs the real 3 kHz per-frame audio/haptics engine (`DualSenseBridgeCompanion.kt:22-25,77-79`).

How the bridge is found: iterate `UsbManager.deviceList`, require Sony VID + DualSense PID, then a vendor-specific interface (`USB_CLASS_VENDOR_SPEC`) containing a bulk OUT endpoint (`DualSenseBridgeCompanion.kt:178-195`).

### 4.1 Control endpoints

All protocol data moves as fixed **64-byte reports** (`REPORT_LENGTH = 64`, `DualSenseBridgeCompanion.kt:28-45`):

| Report | ID | Direction | Meaning |
| --- | --- | --- | --- |
| Status | `0x01` | `GET_REPORT` control IN (`0xC1`, `bRequest 0x31`) | protocol, firmware, link and haptics state |
| Command | `0x02` | `SET_REPORT` control OUT (`0x41`, `bRequest 0x32`) | host command to the bridge |
| ACK | `0x03` | `GET_REPORT` control IN | command result |
| Audio stream | `0x07` | vendor bulk OUT | haptic audio frames |
| Audio fast-fragment | `0x08` | vendor bulk OUT | sub-type inside `0x07` reports |

`getReport()`/`setReport()` are at `DualSenseBridgeCompanion.kt:197-216`. `setReport()` sends the complete 64-byte report as the data stage, with report ID in `wValue` (`bRequest 0x32`).

**Status layout** (`DualSenseBridgeCompanion.kt:218-232`):

| Byte(s) | Meaning |
| --- | --- |
| 0 | `0x01` |
| 5, 6 | Bridge **protocol major, minor** (this firmware reports `1.24`) |
| 7 | `1` = controller connected |
| 11 | `1` = audio recent |
| 12 | `1` = haptics ready |
| 13–14 | Haptics gain percent, little-endian |
| 20 | Flags: `0x01` test busy, `0x08` adaptive triggers busy |
| 25–27 | Firmware version major, minor, patch (README quotes firmware `2.0.1`) |
| 47 | `1` = adaptive-trigger output recent |

**Version echo is required.** Command reports must advertise the protocol version the firmware itself reported (`report[5] = status[5]; report[6] = status[6]`). The comment at `DualSenseBridgeCompanion.kt:261-264` says newer builders advertise minor 25 and older bridges reject that as a bad version; the README records the same quirk: "firmware 2.0.1 reports protocol 1.24; advertising 1.25 fails" (`README.md:70`).

**Commands** (`DualSenseBridgeCompanion.kt:40-45,251-275`):

- `0x01` `CMD_SET_HAPTICS_GAIN` — value 100 used in the test.
- `0x0C` `CMD_SET_TRIGGER_EFFECT_INTENSITY` — value 100.
- `0x0D` `CMD_TEST_ADAPTIVE_TRIGGERS` — built-in mode 1 weapon, 2 vibration, else feedback.
- `0x0E` `CMD_RESET_ADAPTIVE_TRIGGERS`.
- `0x1F` `CMD_PREVIEW_ADAPTIVE_TRIGGER_EFFECT` (2.5 s preview, auto-clears).
- `0x20` `CMD_APPLY_ADAPTIVE_TRIGGER_EFFECT` (persistent; reset cancels).

Command report layout (`DualSenseBridgeCompanion.kt:254-272`): `[0]=0x02`, `[1..4]="DS5B"`, `[5..6]=protocol version`, `[7]=commandId`, `[8]=sequence`, `[9..10]=value little-endian`, `[11..]=extra payload (up to 53 bytes)`. The ACK is polled every 8 ms, at most 25 times; `ack[7]==commandId && ack[8]==sequence`; `ack[9]==0` means accepted, anything else is an error (`DualSenseBridgeCompanion.kt:234-249`).

### 4.2 Full-band haptics frames

`writeHapticFrame(connection, bridge, sequence, hapticEnvelope)` builds one **264-byte compact frame** (`AUDIO_COMPACT_BYTES = 264`). The first 64 bytes are copied from the caller's envelope (a 64-byte block = 32 interleaved left/right s8 samples at 3 kHz), the remaining 200 bytes are zero in this builder (`DualSenseBridgeCompanion.kt:277-300`). It is then split into 57-byte payload fragments (`AUDIO_FRAGMENT_PAYLOAD = 57`, ceiling = 5 fragments) and sent as 64-byte bulk OUT reports:

| Byte | Value |
| --- | --- |
| 0 | `0x07` (`REPORT_AUDIO_STREAM`) |
| 1 | `0x08` (`AUDIO_FAST_FRAGMENT`) |
| 2–3 | Frame sequence, little-endian |
| 4 | Fragment index |
| 5 | Total fragments (5) |
| 6 | Payload length of this fragment |
| 7–63 | 57 bytes of compact frame payload |

Each `bulkTransfer` times out after 45 ms and must return the full 64 bytes, otherwise the caller gets an `IOException` (`DualSenseBridgeCompanion.kt:294-297`). One frame is sent every `FRAME_NANOS = 10_666_667` ns (~93.75 frames/s, `DualSenseBridgeCompanion.kt:37`). The test sine uses the same math as the direct Bluetooth test: `amplitude = percent * 127 / 100`, each sample written to both left and right interleaved bytes (`DualSenseBridgeCompanion.kt:325-341`). It flushes with **four zero frames** because the firmware batches two haptic frames before sending (`DualSenseBridgeCompanion.kt:354-360`).

`AUDIO_FRAME_RATE = 3000f` (`DualSenseBridgeCompanion.kt:36`) names the haptics sample rate, not the report rate: 32 samples per actuator per 64-byte block at 3 kHz is 10.667 ms, matching `FRAME_NANOS`.

## 5. Direct Bluetooth (experimental)

This is the only built-in route that reaches a pad paired to Android's own radio without extra hardware. It is also the least supported: it depends on hidden platform classes and on OEM Bluetooth stacks.

### 5.1 Access: hidden `BluetoothHidHost`

The controller is an already-connected HID device of the phone. The public SDK has no "write an arbitrary output report to a connected Bluetooth HID device" API. (Public `BluetoothHidDevice` is the opposite role — the phone acting as a peripheral.) The app therefore uses the system HID-host profile:

1. `BluetoothAdapter.getProfileProxy(context, listener, HID_HOST_PROFILE)` with `HID_HOST_PROFILE = 4` (`DirectDualSenseBtHidBridge.kt:39,450`).
2. `HiddenApiBypass.addHiddenApiExemptions(...)` exempts `Landroid/bluetooth/BluetoothHidHost;`, `Landroid/bluetooth/BluetoothAdapter;`, `Landroid/bluetooth/BluetoothDevice;` from ART's non-SDK-interface enforcement (`DirectDualSenseBtHidBridge.kt:21,778-782`). The app also documents that these exemptions are broad — they cover all non-SDK members of those classes (`artemis-context/research/open-haptics.md:108-110`).
3. The returned proxy is looked up for methods by reflection, trying the proxy class, the hidden class and its superclasses (`DirectDualSenseBtHidBridge.kt:796-904`). Four shapes are accepted for writes: `sendData(BluetoothDevice, String hex)`, `sendData(BluetoothDevice, ByteArray)`, `setReport(BluetoothDevice, int/byte, String hex)`, `setReport(BluetoothDevice, int/byte, ByteArray)`; reads use `getReport(BluetoothDevice, int reportType, int reportId, int bufferSize)` (`DirectDualSenseBtHidBridge.kt:806-880`).
4. `getReport` does not return data directly: the bridge registers a receiver for the hidden `android.bluetooth.input.profile.action.REPORT` (and `...HANDSHAKE`) broadcasts with the `BLUETOOTH_CONNECT` permission and waits on a latch (`DirectDualSenseBtHidBridge.kt:40-48,484-509,1018`).

`BluetoothHidHost` is `@hide @SystemApi` in AOSP, and its `sendData`/`setReport`/`getReport` are annotated `BLUETOOTH_CONNECT`; `connect`/`disconnect` still require `BLUETOOTH_PRIVILEGED`, which is why the app can send reports but cannot use this route to connect arbitrary devices (`artemis-context/research/open-haptics.md:101-112`). It is an unsupported boundary and a Play-policy risk; keep it optional and isolated.

Output transport selection (`DirectDualSenseBtHidBridge.kt:53-60,400-416,584-640`): cached best mode first, otherwise `SEND_DATA_RAW`, `SET_REPORT_RAW`, `SEND_DATA_HEX`, `SET_REPORT_HEX`; reports with an ID other than `0x31` prefer interrupt data first. "Accepted" from these calls only means the framework queued or accepted the write, not that it reached the radio — the code says Samsung's `BluetoothHidHost` accepts writes before they reach the radio (`DirectDualSenseBt.kt:680-682`, quoted in `artemis-context/research/open-haptics.md:130`). So the app keeps a one-frame cadence and bounded queues.

### 5.2 Report family used over Bluetooth

The `0x02` wired report is **not** used on Bluetooth. Bluetooth output reports are longer vendor containers; the first byte is the report ID and the last four bytes are a CRC in the `0x31`/`0x32`/`0x33`/`0x35`/`0x36`/`0x39` family. Files: `DualSenseBtOutput.kt` (78-byte state), `DualSenseBtAudio.kt` (live audio reports) and `DirectDualSenseBtReportBuilder.kt` (experiments and combined reports), all under `app/src/main/java/com/example/usbbtonandroid/` except the last, which is in `app/src/main/java/com/limelight/dualsense/`.

| ID | Size | Built by | Role |
| --- | --- | --- | --- |
| `0x31` | 78 B | `DualSenseBtOutputBuilder.build()` (`DualSenseBtOutput.kt:19-77`); test reports in `DirectDualSenseBtReportBuilder.kt:292-380,412-493` | Controller state: rumble, triggers, LEDs, lightbar, audio setup; the report the app keeps resending |
| `0x32` | 142 B | `DualSenseBtAudioBuilder.buildWake()` (`DualSenseBtAudio.kt:95-124`); old `DirectDualSenseBtAudioHapticsBuilder` (`DirectDualSenseBtAudioHapticsBuilder.kt:11-22,226-263`) | Wake/activation sub-packets; the old local-haptics builder also used `0x32` |
| `0x33` | 206 B | `DualSenseBtAudioBuilder.write()` with `speakerOpus == null` (`DualSenseBtAudio.kt:46-92`) | Live haptics-only frame |
| `0x35` | 334 B | same `write()` with `speakerOpus != null`; the audio-state-carrier variant is in `DirectDualSenseBtReportBuilder.kt:71-75` | Live haptics + one 200-byte Opus speaker frame; also audio state carrier |
| `0x36` | 398 B | `DualSenseBtAudioBuilder.buildMicrophoneArm()`/`buildDuplexSetup()` (`DualSenseBtAudio.kt:135-238`); `buildCombinedControllerHapticsReport()` (`DirectDualSenseBtReportBuilder.kt:773+`); `buildDirectAudioHapticsReport` | Setup/control container and the combined controller+audio+haptics transport |
| `0x39` | 547 B | `DualSenseBtAudioBuilder.buildTwoFrame()` (`DualSenseBtAudio.kt:10-36`); `DirectDualSenseBtReportBuilder` two-frame builder (`:63-70`) | Two 10.667 ms frames in one write — a catch-up/reference transport, **not** the active one-frame path |

The active direct-Bluetooth path (`DualSenseBtAudio.kt`) came from the awalol/dualsense-bt-haptics reference and DS5Dongle work, while the older `0x32`/`0x36` variants in `DirectDualSenseBtReportBuilder.kt` came from earlier SAxense-style experiments. Both are kept, which is why some sub-packet tags differ.

### 5.3 The `0x31` state report (78 bytes)

Layout from `DualSenseBtOutput.kt:19-77` and `DirectDualSenseBtReportBuilder.kt:25-46,292-316`.

| Byte(s) | Meaning |
| --- | --- |
| 0 | `0x31` |
| 1 | sequence, `(seq & 0x0F) << 4` |
| 2 | `0x10` (or `0xFF` in some legacy variants) |
| 3 | Feature flags 0: `validFlag0(native ? 0xFC : 0x0C, rumbleActive, improved)` |
| 4 | `0xD5` when native Bluetooth audio is armed, else `0x15` |
| 5, 6 | Right motor, left motor |
| 7–10 | Audio volumes/mode, native only: `[7] = 0x7f` on headset route else `0x00`, `[8] = 0x64`, `[9] = 0xFF`, `[10] = 0x01` on headset route else `0x09`; legacy leaves these zero |
| 11 | Mic mute LED: 1 = on |
| 12 | (unused in this layout) |
| 13–23 | Right trigger effect (11 bytes) |
| 24–34 | Left trigger effect (11 bytes) |
| 39 | `0x0A`, native only |
| 40 | `0x03`, native only |
| 41 | Feature flags 2: `validFlag2(0x03, rumbleActive, improved)` |
| 44 | `0x02` |
| 45 | `0x00` |
| 46 | `((playerLeds & 0x1F) \| 0x20)` |
| 47–49 | Red, green, blue |
| 74–77 | CRC-32 (little-endian) |

`buildClassicRumbleReport()` is the same idea with explicit parameters (`DirectDualSenseBtReportBuilder.kt:292-316`). `buildControllerDataReport()` variants (`:677+`) produce `0x32`-wrapped SetStateData blocks for the older path, and `buildRegularVisualReport()` (`:381+`) produces a `0x31` variant for visual-only updates.

**CRC for `0x31`/`0x32`/`0x33`/`0x35`/`0x36`/`0x39`** — ordinary zlib/JDK CRC-32 (reflected polynomial `0xEDB88320`), computed as if the byte `0xA2` came first:

```kotlin
crc.reset(); crc.update(0xA2); crc.update(report, 0, report.size - 4)
// stored little-endian in the final four bytes
```

(`DualSenseBtAudio.kt:82-91,252-261`; `DualSenseBtOutput.kt:67-77`). This matches the external SAxense/dualsense-bt-haptics framing (`artemis-context/research/open-haptics.md:233`).

### 5.4 Live one-frame reports: `0x33` and `0x35`

`DualSenseBtAudioBuilder.write(report, haptics, sequence, packetCounter, speakerOpus, headsetRoute, microphoneEnabled, latencyScale, crc)` (`DualSenseBtAudio.kt:46-92`) is what the running direct-Bluetooth path calls every 10.667 ms.

| Byte(s) | `0x33` (206 B, no speaker) | `0x35` (334 B, with speaker) |
| --- | --- | --- |
| 0–10 | Common header, see below | Common header, see below |
| 11 | `0x92` — haptics sub-packet | `0x93` (internal speaker) or `0x96` (headset), speaker sub-packet |
| 12 | length `0x40` (64) | length `0xC8` (200) |
| 13–76 | 64-byte haptics block | 200-byte Opus frame at 13–212 |
| 213–214 | — | `0x92`, then length `0x40` (64) |
| 215–278 | — | 64-byte haptics block |
| 202–205 | CRC, little-endian | — |
| 330–333 | — | CRC, little-endian |

Common header (bytes 0–10), identical in both sizes (`DualSenseBtAudio.kt:54-56`): `[0]` report ID; `[1] = (seq & 0x0F) << 4`; `[2] = 0x91` (a sized `0x11` config sub-packet); `[3] = 0x07` (config length); `[4] = 0xFE`, or `0xFF` when microphone duplex is enabled (bit 0); `[5..9]` latency scale — the direct path passes `0x80`, the default is 64; `[10]` packet counter.

The tags and lengths are literal: mode bytes carry the `0x80` sized-packet flag (`0x92`, `0x93`, `0x96`), length bytes are plain values (`0x40` = 64, `0xC8` = 200), and `[11]` is *not* the length of the haptics block. Copy the proven values; do not "normalise" them. The unit tests pin exactly these bytes (section 7).

**Scheduled at a fixed grid.** `AUDIO_REPORT_PERIOD_NS = 10_666_667` (~93.75 Hz), `AUDIO_LATENCY_SCALE = 0x80`, `AUDIO_START_FRAMES = 4`, `AUDIO_QUEUE_CAPACITY = 8` (`DirectDualSenseBt.kt:723-736`). `drainAudio()` (`:559-680`) waits on an absolute deadline grid, skips whole missed slots and resynchronises instead of bursting old frames, and on underrun sends one genuinely encoded silence Opus frame (`encodeSpeakerSilence()`, `:429-447,570-575`) plus silent haptics; old media is never repeated. A short media gap after 8 periods releases the combined owner (`COMBINED_ROUTE_RELEASE_NS`, `:728`).

**A 64-byte haptics block is:** 32 samples per actuator, interleaved left/right, signed 8-bit, at **3 kHz** per actuator:

```text
[haptics[0] = L0, [1] = R0, [2] = L1, [3] = R1, ... 64 bytes total]
```

(`DirectDualSenseBtLocalHaptics.kt:19-24`; `DualSenseBtAudio.kt:7,50`). 32 samples at 3 kHz = 10.6667 ms, one report. Haptics and speaker are independent: haptics can be sent with an all-zero speaker slot (`hapticsOnly` still uses `0x33`, `DirectDualSenseBt.kt:430`); speaker audio uses 200-byte Opus frames in the same `0x35` container.

**Audio/haptics producers and arbitration.** `DirectDualSenseBt` can own combined audio+haptics or standalone audio; standalone takes over only after the combined route has been silent for more than 8 periods (`COMBINED_ROUTE_RELEASE_NS`, `DirectDualSenseBt.kt:386-421`). `sendNativeAudio(context, haptics, speakerOpus, ...)` is the entry point; `sendLocalHaptics()` is the software-only test that sends a 64-byte 3 kHz stereo envelope with no speaker slot (`:375-384`). A pure local test sine is in `DirectDualSenseBtLocalHaptics.kt:47-131`: amplitude `percent * 127 / 100`, the same sample in both interleaved lanes, one frame per 10.6667 ms, six zero frames at the end, then a 90 ms drain before releasing the owner.

**State reports while audio is live.** The app sends `0x31` state reports at a reduced cadence during audio (`STATE_INTERVAL_DURING_AUDIO_NS = 32_000_000`, idle `16_000_000`, `DirectDualSenseBt.kt:729-734`) so hidden HID queueing does not delay the media frames. Rumble and trigger changes are merged into those state reports; audio route arming uses `buildDuplexSetup()` first and then `0x31` with `nativeBluetoothAudio = true` (`:363-367,492-510,695-712`).

### 5.5 Resampling for Bluetooth haptics

The host/USB source is 48 kHz, 4 channels, S16LE; Bluetooth wants 3 kHz stereo s8. `NativeBluetoothHapticsResampler` (`DualSenseAudioBridge.kt:515-664`) does, per channel:

- 127-tap Blackman-windowed sinc FIR, cutoff 1.4 kHz (`:636-638,646-662`);
- decimation by 16 (`:579-583,637`), i.e. 48 000 → 3 000 Hz;
- quantise: `(sample * 127.0 * 2.0 / 32768.0).roundToInt().coerceIn(-128,127)` — the ×2 "transport gain" preserves the waveform and matches the reference transport (`:621-626,639`); it does not synthesise compatible/legacy rumble;
- 64 bytes per report, stereo interleaved, sent when full (`:583-590`).

The speaker pair is a separate path: 512 source frames (2 048 bytes stereo S16) are converted to 480 frames (15/16 rate conversion, `dualsense_iso.cpp:63-79`) and Opus encoded to one 200-byte 10 ms frame (`DualSenseAudioBridge.kt:531-570,641-644`). After 50 silent speaker frames the direct path signals silence so accumulated queue drift can be discarded (`:633-634,544-560`).

## 6. Android API capability matrix

| API / class | Public? | Our code | What it can do here |
| --- | --- | --- | --- |
| `UsbManager`, `UsbDevice`, `UsbDeviceConnection` (control + bulk/interrupt transfers, `claimInterface`, `openDevice`) | Public SDK | `DualSenseWiredOutput.kt`, `DualSenseController.java`, `DualSenseBridgeCompanion.kt` | Everything in sections 3 and 4 except isochronous |
| USB Audio Class streaming | Public descriptor model, **no public ISO transfer** | `DualSenseAudioBridge.kt` | Alternate setting and endpoint are read via public USB APIs; the transfer is done by `usbfs` |
| Linux `usbfs` ioctls (`usbdevice_fs.h`) on the fd from `UsbDeviceConnection` | Kernel interface, via JNI | `dualsense_iso.cpp` | Isochronous 4-channel 48 kHz PCM (section 3.4) |
| Standard Android input (HID input reports as `InputDevice`) | Public | `DualSenseController.java`, input driver | Reading buttons/sticks/touch/motion, battery; not output |
| `BluetoothHidHost` (`sendData`, `setReport`, `getReport`) | **Hidden** `@hide @SystemApi` | `DirectDualSenseBtHidBridge.kt` | Raw output reports to an already-connected Bluetooth HID device |
| `HiddenApiBypass` (LSPosed, `org.lsposed.hiddenapibypass`) | Third-party library | `DirectDualSenseBtHidBridge.kt:21,778` | Exempts hidden classes from ART non-SDK enforcement; unsupported; Play-policy risk |
| `BluetoothAdapter.getProfileProxy`, `BluetoothDevice`, `BLUETOOTH_CONNECT` | Public calls; profile proxy class is hidden | `DirectDualSenseBtHidBridge.kt:450,1018` | Obtaining the proxy and permissions |
| `BluetoothHidDevice` | Public | — | Wrong role: the phone would be the HID peripheral, not host |
| GATT (`BluetoothGatt`) | Public | — | No documented DualSense haptics service; not used |
| `android.hardware.hid.HidManager` / `HidDevice.sendOutputReport` | Public docs, API 37.1; AOSP `@FlaggedApi` | Not used | Needs `ACCESS_HID` (protection `internal\|appop`), feature flag and allowlisting; absent from this tree's compileSdk 36 |
| External USB-Bluetooth-HCI dongle | Public USB + own stack | `DualSenseBridge.kt`, `HciUsbController.kt` | Full HCI/L2CAP/HIDP path from the app; extra hardware |

Sources for the hidden-API and 37.1 statements: `artemis-context/research/open-haptics.md:83-95,101-112,129-133,149,166,171-180` and `artemis-context/research/EXTERNAL_RESEARCH_SYNTHESIS.md:17-19`. The Moonlight Android feature request that asked for public USB adaptive-trigger support is [moonlight-stream/moonlight-android#1633](https://github.com/moonlight-stream/moonlight-android/issues/1633); its saved comments were empty in the research snapshot, and the reporter's claim of working Bluetooth triggers on a Galaxy S23 / Android 17 is a user report, not a specification (`open-haptics.md:12,25-31`; `EXTERNAL_RESEARCH_SYNTHESIS.md:12-17`).

## 7. Test vectors asserted by unit tests

These are not derived from hardware captures; they are the exact byte values the existing JVM tests check. They are still the most reliable way to confirm your builder matches ours before touching a controller.

`app/src/test/java/com/limelight/dualsense/DualSenseRumbleProtocolTest.kt`:

- Improved rumble: `supportsImprovedRumble(0x0df2, 0x0200) == true`, `(0x0ce6, 0x0223) == false`, `(0x0ce6, 0x0224) == true`, `(0x0ce6, 0) == true` (`:12-17`).
- `validFlag0(0xFC,true,true)=0xFE`, `validFlag2(0x03,true,true)=0x07`, `validFlag0(0xFC,false,true)=0xFC`, `validFlag2(0x03,false,true)=0x03`, `validFlag0(0xFC,true,false)=0xFF`, `validFlag2(0x03,true,false)=0x03` (`:19-26`).
- BT state, built by `com.example.usbbtonandroid.DualSenseBtOutputBuilder`: left `0x44`, right `0x22`, RGB `0x12 0x34 0x56`, native improved → `[0]=0x31, [3]=0xFE, [5]=0x22, [6]=0x44, [41]=0x07, [47]=0x12`; zero native improved → `[3]=0xFC, [41]=0x03`; non-native improved → `[3]=0x0E, [41]=0x07`; non-native idle → `[3]=0x0C, [41]=0x03`; legacy non-native → `[3]=0x0F, [41]=0x03` (`:28-67`).

`app/src/test/java/com/limelight/dualsense/DirectDualSenseBtReportBuilderTest.kt`:

- State/classic-rumble report left `0x44`, right `0x22`, LED ready on, mask `0x15`, RGB `12 34 56`: size 78, `[0]=0x31, [4]=0x22, [5]=0x44, [44]=0x01, [45]=0x15, [46]=0x12, [47]=0x34, [48]=0x56` (`:19-30`).
- Trigger side offsets: right type `0x27` at `[12]` with data `0x20+i` at `[13+i]`; left type `0x26` at `[23]` with data `0x10+i` at `[24+i]` (`:33-42`).
- Combined controller+audio+haptics: size 398, `[0]=0x36, [78]=0x5A` (first Opus byte), `[278]=0x92, [279]=0x40`, haptics start at `[280]` (`:44-56`).
- Audio state carrier: `[0]=0x35`, `[257]=0x01, [258]=0x15` (`:58-68`).
- "Proven bridge state layout": `[0]=0x31, [46]=0x2A, [47]=0x12, [48]=0x34, [49]=0x56` for player LED mask `0x0A`, RGB `12 34 56` (`:70-81`).

`app/src/test/java/com/limelight/dualsense/usb/DualSenseUsbRouteSelectorTest.kt`:

- active device wins over the first DualSense in enumeration order (`:18-22`);
- active device wins even when it is not first/last (`:24-28`);
- without an active driver the first DualSense is chosen (`:31-35`);
- an active name that is no longer attached falls back to the first DualSense (`:37-41`);
- non-DualSense devices are skipped and a non-DualSense active name never wins (`:43-54`); no candidates or no DualSense identity → `null` (`:67-69`).

## 8. Known unknowns and gaps

Do not present these as working:

1. **Adaptive-trigger force on Bluetooth.** The direct-BT route sends trigger effects inside the `0x31` state report. Strength is quantised: `setTriggerRumble()` maps the 16-bit host values to a 6-bit amplitude (`(value & 0xffff) * 0x3f / 65535`, `DirectDualSenseBt.kt:241-243`); full analogue force semantics and all trigger modes on BT are unverified and device-dependent. The USB trigger layouts above are the ones the tests cover.
2. **HD haptics frames on Bluetooth.** BT gets a 3 kHz stereo s8 waveform, not the 48 kHz 4-channel stream. Whether the controller internally interpolates is not something this app controls or asserts.
3. **Speaker + haptics + mic together.** The code can arm duplex microphone and send `0x35` with Opus, but simultaneous speaker, haptics, microphone and trigger/rumble traffic has not been matrix-tested across devices (research risk list, `artemis-context/research/open-haptics.md:356-359`).
4. **Acceptance ≠ delivery.** Hidden-HID writes may be accepted and delayed or dropped by the OEM stack; the app's diagnostics deliberately separate "sent" from "played".
5. **`0x39` two-frame reports.** Built and tested at the byte level, but the active direct path sends one frame per 10.667 ms; whether a given stack accepts a 547-byte write and delivers both frames is unproven (`DirectDualSenseBtHidBridge.kt:584-640` notes vendor stacks may accept but not deliver).
6. **Control reports / feature reports on BT.** Read via hidden `getReport`; the app uses the `0x31` input report for jack/mic state and polls the jack at 1 s. Feature report handshakes depend on OEM broadcasts and are not a public API.
7. **`0x32`/`0x36` sub-packet variants.** Several experimental builders coexist (`DirectDualSenseBtReportBuilder.kt:536-770`); only the `0x33`/`0x35` live path and the `0x31` state are used by the current direct-BT implementation. Which variants older firmware accepts is not established.
8. **USB ISO robustness.** The `usbfs` implementation is Linux-specific, needs the right alternate setting and endpoint, and has only been exercised on a small set of phones. Underruns are zero-filled and old data is dropped; expect tuning per device.
9. **USB audio source.** Native waveform haptics require a compatible host (matched Apollo Extended sends 4-channel PCM; see `docs/RAJ_DUALSENSE_FORK.md` and the policy/lease description there). Without that host, USB can still deliver classic rumble, triggers and LEDs. The app does not derive haptics from ordinary game audio.
10. **Console/host quirks.** The DS5_Bridge firmware protocol echo (report the firmware's own major/minor, e.g. `1.24`, not the latest) is one concrete quirk. PS5CTBRO-derived wake sequences and Samsung/Windows Bluetooth behaviour are empirical notes, not a vendor contract.
11. **API 37.1 `HidManager`.** A watch item only (feature-flagged, `ACCESS_HID` internal/appop, compileSdk 36 here). It is not used or tested by this app.
12. **Licence scope.** This document is descriptive; it does not relicense upstream research or the hidden-API library.

## 9. How to implement your own (checklist)

1. **Start with USB HID only.** Request USB permission, claim the HID interface (release it again if you are not taking exclusive input), send the 63-byte `0x02` report with classic `SET_REPORT` (62-byte payload, ID in `wValue`) or an interrupt OUT transfer if you own the interface. Verify rumble, triggers, LED and mute LED against the vectors in section 7.
2. **Add the feature-version read** (GET_REPORT `0x20`) and choose improved vs legacy rumble flags. Test on DualSense (0x0CE6) and Edge (0x0DF2).
3. **Add USB audio** by reading the audio descriptor, selecting the streaming alternate setting, claiming it and driving isochronous OUT through `usbfs`; send 4-channel 48 kHz S16LE, keep the ISO clock alive, and re-send the audio route wake after `SETINTERFACE`. Expose only capability-probed features.
4. **Keep your controller ownership explicit.** If you also run a raw HID driver, route audio/HID output to its device, not to the first entry in `deviceList`.
5. **Do not start with hidden Bluetooth APIs.** If you want the built-in-radio path, isolate it behind a feature flag and try `sendData`/`setReport` shapes one by one with a one-frame queue; treat accepted as "queued". Keep USB as the fallback and do not claim HD haptics on BT.
6. **Prefer a public-hardware wireless path** (an adapter like DS5_Bridge, or your own HCI dongle stack) if you need wireless without hidden APIs. The companion protocol in section 4 is a concrete, public-USB example.
7. **Test with byte vectors first, hardware second.** The JVM tests in section 7 need no controller. For anything timing-related, measure scheduler lateness and dropped frames rather than trusting a UI toggle.
8. **Do not use hidden APIs in Play-distributed or upstream builds.** Keep licence notices and credits for whatever community research you use.

## 10. File map

| Area | File(s) |
| --- | --- |
| USB identity, HID reports, trigger/LED, audio route wake | `app/src/main/java/com/limelight/dualsense/usb/DualSenseWiredOutput.kt`, `app/src/main/java/com/example/usbbtonandroid/DualSenseRumbleProtocol.kt` |
| USB device ownership / raw driver | `app/src/main/java/com/limelight/binding/input/driver/DualSenseController.java`, `app/src/main/java/com/limelight/dualsense/usb/DualSenseUsbRouteSelector.kt` |
| USB audio bridge, resampler, Opus speaker | `app/src/main/java/com/limelight/dualsense/DualSenseAudioBridge.kt` |
| Native isochronous USB + Opus helpers | `app/src/main/jni/moonlight-core/dualsense_iso.cpp` |
| DS5_Bridge companion protocol | `app/src/main/java/com/limelight/dualsense/DualSenseBridgeCompanion.kt` |
| Direct BT hidden HID access | `app/src/main/java/com/limelight/dualsense/DirectDualSenseBtHidBridge.kt` |
| Direct BT orchestration / cadence / arbitration | `app/src/main/java/com/limelight/dualsense/DirectDualSenseBt.kt`, `DirectDualSenseBtLocalHaptics.kt` |
| BT report builders | `app/src/main/java/com/example/usbbtonandroid/DualSenseBtAudio.kt`, `DualSenseBtOutput.kt`, `DirectDualSenseBtAudioHapticsBuilder.kt`, `DirectDualSenseBtCrc.kt`; `app/src/main/java/com/limelight/dualsense/DirectDualSenseBtReportBuilder.kt` |
| Unit tests | `app/src/test/java/com/limelight/dualsense/` (`DualSenseRumbleProtocolTest.kt`, `DirectDualSenseBtReportBuilderTest.kt`, `usb/DualSenseUsbRouteSelectorTest.kt`) |
| Background and provenance | `LICENSES/README.md`, `README.md`, `docs/RAJ_DUALSENSE_FORK.md`, `artemis-context/research/open-haptics.md` (outside the app tree) |
