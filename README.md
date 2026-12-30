# Artemis Android Extended — Wireless DualSense Fork

> **Unofficial experimental fork by R3VALATiON.** Based on [Artemis Android](https://github.com/ClassicOldSong/moonlight-android) and [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended). Builds are not official upstream releases and imply no upstream endorsement. Report fork-specific issues here.

Artemis Android Extended is a game-streaming client for Android phones and tablets that connects to your PC (Apollo Extended, Apollo, or Sunshine) over your local network or internet. This fork focuses on bringing native PlayStation DualSense features—adaptive triggers, full-band HD haptics, lightbar/player LEDs, touchpad, gyro, and microphone controls—to wireless and wired controllers, including direct Android Bluetooth, DS5_Bridge/Pico USB adapters, and external USB Bluetooth HCI dongles.

It also adds **Remote Play** (Chiaki-NG integration): a persistent "Remote Play" option on the home/computers screen that lets you stream from a PS5/PS4 over your local network (LAN) or over the internet via PlayStation Network (PSN), even when no PCs are discovered.

**Latest release (experimental pre-release):** [v31.1.2 — Eclair hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.2) ([notes](releases/v31.1.2-eclair.md)) — **the grid long-press menus and the controller-shortcut capture prompt are now rounded Material 3 Expressive dialogs**, and the **Galaxy Tab S6 Book Cover Keyboard touchpad now moves the pointer in the right direction** (its 90°-rotated relative axes are corrected). Carries forward [v31.1.1 — Eclair hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.1) ([notes](releases/v31.1.1-eclair.md)): every popup and settings dialog on the unified rounded Material 3 style and repaired controller glyph / punctuation strings; [v31.1.0 — Eclair](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.0) ([notes](releases/v31.1.0-eclair.md)): PSN connect crash fix (libcurl eventfd double-close, CVE-2025-0665 backport), Android Keystore vault for the Moonlight client key, public-API wired USB haptics with protocol reference, and active-DualSense route preference. Also carries forward [v31.0.1 — Danish hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.1): Remote Play video resume, Put console to sleep, PS5 **Video codec** (Auto / H.265 HEVC / H.264 AVC) and Streaming Settings split into **PC streaming**, **PS5 streaming** and **App**. Assets: `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64` debug APKs plus `SHA256SUMS.txt` and the corresponding-source archive `chiaki-ng-75b4612-artemis-source.tar.gz`. Tag `v31.1.2` → `wp-n1-traffic` tip. Previous builds: [v31.1.1 — Eclair hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.1) ([notes](releases/v31.1.1-eclair.md)) · [v31.1.0 — Eclair](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.0) ([notes](releases/v31.1.0-eclair.md)) · [v31.0.1 — Danish hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.1) ([notes](releases/v31.0.1-danish.md)) · [v31.0.0 — Danish](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.0) · [v30.0.0 — Churro](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v30.0.0) ([notes](releases/v30.0.0-churro.md)) · older: [v20.2.9](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.9). · Active branch: [`wp-n1-traffic`](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/wp-n1-traffic) · Build docs: [BUILD_NOTES.md](BUILD_NOTES.md) · [BUILD_NOTICE.md](BUILD_NOTICE.md)

---

## Remote Play (home screen)

A persistent **Remote Play** grid item (flat white PS5 system icon) appears on the Artemis computers/home screen **always**, even when no PCs are discovered. Tapping it opens the Remote Play screen, which can switch between **Local (LAN) Remote Play** and **Remote Play (Internet / PSN)**.

### PlayStation Network sign-in — in your browser, passkeys supported

- **Browser is the default.** Sign-in opens Sony's page in your phone's browser (Chrome Custom Tabs), so **passkeys**, saved passwords and 2FA use Android's native UI. The in-app WebView is kept only as an explicit fallback — a WebView cannot use platform passkeys.
- **Harvesting the sign-in key:** when Sony finishes, the browser lands on `remoteplay.dl.playstation.net/remoteplay/redirect?code=…`. Android cannot route that HTTPS URL back to Artemis automatically, so capture it with the **✓ action button in the Custom Tab toolbar**, with browser **Share → Artemis**, or by pasting the redirect URL into Artemis. Artemis exchanges the code for PSN tokens automatically.
- Tokens live in **AndroidX EncryptedSharedPreferences** backed by the **Android Keystore** (AES-GCM); the PSN Account ID is derived from the token response, so you sign in once and never re-enter an 8-digit PIN.
- A stable device identifier (`duid`) is generated once and sent with the OAuth request — Sony's PSN signaling WebSocket requires it (it answers `403` without it).
- The Moonlight **client private key** (`client.key`) is sealed with **AES-256-GCM under a non-exportable Android Keystore key** (`artemis_credential_vault_v1`). Keys written by older builds are migrated on first load; on Android 5.x (no Keystore AES API) the key remains in app-private plaintext storage.

### Linked consoles → tap → connect with the PSN token (no 8-digit code)

- Once signed in, **Linked PlayStation consoles (PSN)** lists every PS5/PS4 linked to the account with its Remote Play enabled status; **Refresh** re-queries PSN and re-scans the LAN.
- **Tap a console** to open a Material 3 Expressive bottom sheet that expands fully on its own (no swipe needed). It shows the console name and Remote Play status, the local-network address it found (or the last saved one), the pairing state ("Registered · key saved on this device" or "Automatic over PSN · no code needed"), and the console ID, then offers:
  - **Connect over PSN** — Sony's PSN signaling / holepunch flow wakes the console and registers Artemis automatically with the console through PlayStation Network, so no 8-digit pairing code is needed.
  - **Connect over Local IP** — uses the console's LAN address (auto-discovered and matched to the PSN console, e.g. `192.168.2.242`) and the saved registration key.
  - **Cancel**.
- The registration Artemis receives through PSN is saved ("Registered · key saved on this device"), so later Local IP connections start immediately without any pairing step.

### Streaming backend

- Native **Chiaki-NG (`libchiaki`)** session: PSN/local connect, H.264/HEVC hardware decode to a `SurfaceView`, Opus audio decode, and an on-screen virtual controller (D-pad, sticks, face buttons, L1/R1/L2/R2, L3/R3, Share, PS, Options, touchpad).
- Compatible down to **Android 5.0 (API 21)**, with TLS trust exported from the system CA store on Android 7–13, a multicast lock for UDP LAN discovery up to Android 13, and codec fallbacks where low-latency flags or HEVC are unavailable.
- A latency pass over video, audio and input is included in v30.0.0.
- **PS5 video codec (v31.0.1):** Settings → PS5 streaming → Video codec — **Auto** (HEVC when hardware HEVC decoding exists, otherwise H.264), **H.265 (HEVC)** or **H.264 (AVC)**. Applies to the next PS5 session; PC streams keep their own codec settings and PS4 stays H.264.
- **Resume and disconnect (v31.0.1):** after leaving the app and coming back, a live session's decoder is recreated, primed with cached H.265 parameter sets and asks the console for an IDR keyframe, so video resumes. Back / Disconnect opens a confirmation dialog with an unchecked **Put console to sleep** checkbox (ticked = Rest Mode via Chiaki `GOTO_BED`; unticked = console stays awake).

---

## DualSense Connection Modes

Supports end-to-end DualSense features alongside [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended) (Xbox 360, DS4, and native DS5 host emulation). Standard Sunshine/Apollo hosts still work, but native DS5 emulation requires Apollo Extended.

| Mode | Hardware needed | Haptics & Triggers | Built-in Mic | Status |
|---|---|---|---|---|
| **Direct Bluetooth** | None (Android 12+) | Classic HID reports (`0x31`/`0x32`/`0x36`/`0x39`), full-band haptics & Feedback/Weapon/Vibration triggers | No (use device mic) | Hardware-validated on Galaxy Tab S6 |
| **DS5_Bridge / Wired USB** | USB cable or RPi/Pico adapter | Direct USB HID + vendor bulk full-band audio-haptics (3 kHz stereo envelope) & companion triggers | Yes (wired USB) | Owner-confirmed smooth haptics; trigger ACKs verified |
| **Bluetooth HCI Bridge** | External USB BT dongle | Full HCI DualSense path, battery lightbar & low-battery blink | Yes | Supported (experimental) |

**Features across supported modes:** adaptive triggers, full-band/native HD haptics & classic rumble, RGB lightbar & player LEDs, multi-touch touchpad, gyro/motion, controller speaker/headset-jack routing with auto-fallback, and global mute-button gating with in-stream status feedback.

### DualSense haptics protocol reference & the public-API USB path

For developers who want to understand or reimplement what this app sends, [`docs/DUALSENSE_HAPTICS_PROTOCOL.md`](docs/DUALSENSE_HAPTICS_PROTOCOL.md) documents the actual wired USB HID feedback report layout, the four-channel USB audio path, the DS5_Bridge vendor protocol, the experimental direct-Bluetooth HID reports, resampling/cadence details, test vectors from our unit tests, the Android API capability matrix and the known gaps.

The wired USB haptics code lives in its own `com.limelight.dualsense.usb` package and uses only documented Android USB APIs (`UsbManager`, `UsbDeviceConnection`, standard HID class requests and the Linux `usbfs` isochronous path for the native audio stream). It exposes the `DualSenseHapticsTransport` description and `DualSenseUsbCapabilityDetector`, and the wired diagnostics panel lists its capabilities as **USB (public API)**. Direct Bluetooth haptics stays opt-in and experimental because it needs the hidden `BluetoothHidHost` profile proxy; diagnostics label it **Bluetooth HID (experimental, hidden API)**.

## Settings, Controls & Streaming Features

- **Bridge Settings UI:** grouped outlined panels with Android-native switches, compact `Effect`/`Apply to` dropdowns, live sticks/triggers/buttons readout, exclusive controller capture while tests are active, and automatic test reset on leaving settings.
- **Microphone Forwarding:** streams the Android device mic or a confirmed unique DualSense USB mic to Apollo Extended as a Steam Streaming Microphone. Fresh streams start muted; hardware mute is additive and cannot clear software mute.
- **Input & Convenience:** customizable gyro aim (right stick or KBM mouse), Controller KBM Mode with import/export presets, controller-navigable fullscreen Quick Menu, settings search, and selectable Android or Windows volume buttons (Windows requires [PowerToys Keyboard Manager](https://learn.microsoft.com/windows/powertoys/keyboard-manager)).

## Key Quirks & Recommended Settings

- **Low latency while keeping DS5 identity:** set `dualsense_audio_mode=off` and `native_feedback_traffic=off` if you see lag from the native audio/HD-haptics pipeline. Keep `native_dualsense_emulation=true`—turning it off causes a fallback from **DS5 → DS4** on Apollo.
- **Direct Bluetooth setup:** grant **Nearby devices (`BLUETOOTH_CONNECT`)** permission; the hidden `HID_HOST` profile proxy must warm up on the main Looper thread (handled by `DirectDualSenseBt.warmUp()`). Classic HID haptics do **not** rely on Android A2DP/Bluetooth audio profiles.
- **PSN Remote Play is experimental:** passkeys need a system browser with passkey support; finish the redirect with ✓ in the Custom Tab toolbar, Share → Artemis, or the paste field. The PS5 must have Remote Play enabled and be linked to the signed-in PSN account; PSN signaling can wake it from Rest Mode when network wake is enabled there. In v31.0.0 both routes were verified end-to-end on the Galaxy Tab S6 — sign-in with a passkey, **Connect over PSN** (holepunch + PIN-less auto-registration), then **Connect over Local IP** with the saved key. PSN Internet remains preview quality; other NAT types are untested.
- **Console chooser sheet (v31.0.0):** tapping a console slides the sheet up fully expanded on its own; drag it down, tap **Cancel**, or press Back to close it without connecting. If Remote Play is off on the console, the sheet shows a warning instead of the connect actions.
- **Streaming Settings sections (v31.0.1):** the list is grouped under full-width **PC streaming**, **PS5 streaming** and **App** headings (divider + title + subtitle). Settings search keeps each heading only when something under it matches.
- **If video does not come back after leaving the app (v31.0.1+):** the resume fix needs the session to still be alive; if Android ended it in the background, reconnect from Remote Play. **PSN connect `fdsan` crash:** fixed in v31.1.0 by backporting the libcurl eventfd double-close fix (CVE-2025-0665); 4/4 consecutive PSN connects in one process succeeded on the tablet. PSN holepunch can still occasionally fail in chiaki's certificate-chain recovery (`Network error`) or stall — retrying later works. If an `fdsan` abort ever reappears, capture logcat around `Abort message` and report it.
- **DualSense audio bridge (v30.0.0):** the physical headset-jack poll now only changes routing in `auto` mode; explicit `usb_headset` / `usb_speaker` / `haptics_only` / `off` choices are no longer overridden. USB permission recovery, wired queue flush on stop, short haptics-only bursts and 32 ms state reports during Bluetooth audio are fixed in code and compiled; runtime confirmation with a controller attached is still pending.
- **DS5_Bridge firmware quirks:** firmware `2.0.1` reports protocol `1.24`; advertising `1.25` fails.
- **Privacy:** temporary tablet accelerometer/gyroscope diagnostic code (`TabletVibrationSensorMonitor`) has been completely removed from release builds.

## Known WIP / Next Steps

- Confirm the WP-A1 DualSense audio-bridge fixes and the WP-A1/v31.1.0 USB diagnostics + route preference on hardware (USB dongle, Direct Bluetooth, HCI), then run a clean no-trace A/B latency comparison with DS5 identity preserved.
- Run a clean no-trace latency comparison for PSN Internet and Local IP Remote Play on the v31.1.0 build; the functional PSN sign-in → holepunch → streaming, Local IP and HOME → resume paths were verified on the Galaxy Tab S6.
- Finish vault validation with a fresh Moonlight pairing/login using the sealed `client.key`, and watch for any remaining PSN holepunch robustness issues (AIA certificate-chain recovery, stalls) now that the `fdsan` eventfd double-close is fixed.
- Tune full-band haptics jitter and confirm physical feel of companion Weapon/Vibration trigger modes.
- Complete remaining player/route ownership (WP-P1), hardware mic route/marker validation (WP-M1), activity-level fake-clock policy tests (WP-N1), automatic `BLUETOOTH_CONNECT` prompt, and cross-platform parity validation (Windows V2 Qt, Linux, Steam Deck, OnePlus 12).
- The default branch of this repository carries the front-page documentation; the Android source for the current release is on `wp-n1-traffic`.

## Credits

### Maintainer

- **R3VALATiON** — this personal experimental fork (*Artemis DS Personal Test*): native DualSense audio/haptics bridge, Bluetooth HID and USB HCI work, PSN Remote Play integration and Android UI.

### Streaming foundations

- [Moonlight Android](https://github.com/moonlight-stream/moonlight-android) and [moonlight-common-c](https://github.com/moonlight-stream/moonlight-common-c) — the Moonlight contributors. Low-latency streaming client and core (GPL-3.0). `moonlight-common-c` bundles [ENet](https://github.com/lsalzman/enet) by Lee Salzman (MIT) and Reed-Solomon FEC by Luigi Rizzo, Alain Knaff, Iwan Timmer and contributors (BSD-style).
- [Artemis Android](https://github.com/ClassicOldSong/moonlight-android) — **ClassicOldSong** and contributors. The Extended Android client this fork is based on (GPL-3.0).
- [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended) and [Moonlight Extended](https://github.com/Taveszfito/moonlight-extended) — **Taveszfito**. Paired host and Windows client whose DualSense features this project works with.
- [Sunshine](https://github.com/LizardByte/Sunshine) — **LizardByte** and contributors. Open-source streaming host compatible with this client (GPL-3.0).

### DualSense & haptics

- **Idkiamaguy645** / [CloudPad-Android-Dualsense-Wireless](https://github.com/TechAntohere/CloudPad-Android-Dualsense-Wireless) (published by **TechAntohere**; CloudPad contributors) — Android wireless DualSense HID reference.
- [SundayMoments/DS5_Bridge](https://github.com/SundayMoments/DS5_Bridge) — companion bulk protocol reference for wired DS5_Bridge / Pico-style adapters.

### PlayStation Remote Play

- [Chiaki-NG](https://github.com/chiaki-ng/chiaki-ng) (`libchiaki`) — **the Chiaki-NG contributors**; next generation of Chiaki originally by **thestr4ng3r**. License: AGPL-3.0-only with the OpenSSL exception.
- [Chiaki-NG (Android)](https://github.com/SalamiTheMan/chiaki-ng-android-extended) — **SalamiTheMan**. Android port and tuning from which our Remote Play flow and PSN sign-in are adapted. License: AGPL-3.0-only with the OpenSSL exception.
- **Sony Interactive Entertainment** — PSN OAuth2 endpoints and the Remote Play console registration flow. PlayStation, PS4 and PS5 are trademarks of Sony Interactive Entertainment Inc.

### Open-source libraries

- **AndroidX** and **Material Components for Android** — Google and the Android open-source community. Apache-2.0.
- **OpenSSL** — The OpenSSL Project / OpenSSL Software Foundation. Apache-2.0.
- **Opus** — Xiph.Org Foundation and contributors. BSD-3-Clause.
- **libcurl** — Daniel Stenberg and contributors. curl licence.
- **json-c** — Eric Haszlakiewicz and contributors. MIT.
- **miniupnpc** — Thomas Bernard and contributors. BSD-3-Clause.
- **nanopb** — Petteri Aimonen. zlib.
- **Jerasure** and **GF-Complete** — James S. Plank, Kevin M. Greenan, Ethan L. Miller and contributors. BSD-3-Clause.
- **ENet** — Lee Salzman. MIT.
- **Reed-Solomon FEC** (`fec.c` in moonlight-common-c) — Luigi Rizzo, Alain Knaff, Iwan Timmer and contributors. BSD-style.
- **Simple Icons** — "Playstation" menu icon from [simpleicons.org](https://simpleicons.org/). CC0-1.0 (attribution appreciated but not required). Trademark caveat: CC0 does not grant trademark rights; "PlayStation"/"PS5" and console design are Sony trademarks — confirm trademark clearance before shipping.
- **Google Material Design Icons** — Quick Menu vector icons prefixed `ic_qm_` are derived from Material Symbols / Material Design Icons (Google LLC, Apache-2.0). See [MATERIAL_ICONS_NOTICE.md](MATERIAL_ICONS_NOTICE.md).

The same credits are available in the app under **Settings → Misc → Credits & licenses**.

`BUILD_NOTICE.md` describes the unofficial personal-preview status of these builds. This repository is **GPL-3.0** (`LICENSE.txt`); the verbatim GPL-3.0 and AGPL-3.0-only-OpenSSL (Chiaki-NG) texts, the curl licence and the component → licence map are in [`LICENSES/`](LICENSES/README.md). Chiaki-NG's exact upstream revision, dependency pins and our local patches are documented in [`third-party/chiaki-ng/`](third-party/chiaki-ng/README.md); releases that ship a Remote Play APK also carry a corresponding-source archive on the same release page.
