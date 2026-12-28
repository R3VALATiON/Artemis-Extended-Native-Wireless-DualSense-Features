# Artemis Android Extended — Wireless DualSense Fork

> **Unofficial experimental fork by R3VALATiON.** Based on [Artemis Android](https://github.com/ClassicOldSong/moonlight-android) and [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended). Builds are not official upstream releases and imply no upstream endorsement. Report fork-specific issues here.

Artemis Android Extended is a game-streaming client for Android phones and tablets that connects to your PC (Apollo Extended, Apollo, or Sunshine) over your local network or internet. This fork focuses on bringing native PlayStation DualSense features—adaptive triggers, full-band HD haptics, lightbar/player LEDs, touchpad, gyro, and microphone controls—to wireless and wired controllers, including direct Android Bluetooth, DS5_Bridge/Pico USB adapters, and external USB Bluetooth HCI dongles.

**Latest release:** [v20.2.6-exp-dualsense-2026-12-27 — ARM64 APK, release notes & SHA-256](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.6-exp-dualsense-2026-12-27) · Active branch: [`wp-n1-traffic`](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/wp-n1-traffic) · Build docs: [BUILD_NOTES.md](BUILD_NOTES.md) · [BUILD_NOTICE.md](BUILD_NOTICE.md)

---

## DualSense Connection Modes

Supports end-to-end DualSense features alongside [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended) (Xbox 360, DS4, and native DS5 host emulation). Standard Sunshine/Apollo hosts still work, but native DS5 emulation requires Apollo Extended.

| Mode | Hardware needed | Haptics & Triggers | Built-in Mic | Status |
|---|---|---|---|---|
| **Direct Bluetooth** | None (Android 12+) | Classic HID reports (`0x31`/`0x32`/`0x36`/`0x39`), full-band haptics & Feedback/Weapon/Vibration triggers | No (use device mic) | Hardware-validated on Galaxy Tab S6 |
| **DS5_Bridge / Wired USB** | USB cable or RPi/Pico adapter | Direct USB HID + vendor bulk full-band audio-haptics (3 kHz stereo envelope) & companion triggers | Yes (wired USB) | Owner-confirmed smooth haptics; trigger ACKs verified |
| **Bluetooth HCI Bridge** | External USB BT dongle | Full HCI DualSense path, battery lightbar & low-battery blink | Yes | Supported (experimental) |

**Features across supported modes:** adaptive triggers, full-band/native HD haptics & classic rumble, RGB lightbar & player LEDs, multi-touch touchpad, gyro/motion, controller speaker/headset-jack routing with auto-fallback, and global mute-button gating with in-stream status feedback.

## Settings, Controls & Streaming Features

- **Bridge Settings UI:** grouped outlined panels with Android-native switches, compact `Effect`/`Apply to` dropdowns, live sticks/triggers/buttons readout, exclusive controller capture while tests are active, and automatic test reset on leaving settings.
- **Microphone Forwarding:** streams the Android device mic or a confirmed unique DualSense USB mic to Apollo Extended as a Steam Streaming Microphone. Fresh streams start muted; hardware mute is additive and cannot clear software mute.
- **Input & Convenience:** customizable gyro aim (right stick or KBM mouse), Controller KBM Mode with import/export presets, controller-navigable fullscreen Quick Menu, settings search, and selectable Android or Windows volume buttons (Windows requires [PowerToys Keyboard Manager](https://learn.microsoft.com/windows/powertoys/keyboard-manager)).

## Key Quirks & Recommended Settings

- **Low latency while keeping DS5 identity:** set `dualsense_audio_mode=off` and `native_feedback_traffic=off` if you see lag from the native audio/HD-haptics pipeline. Keep `native_dualsense_emulation=true`—turning it off causes a fallback from **DS5 → DS4** on Apollo.
- **Direct Bluetooth setup:** grant **Nearby devices (`BLUETOOTH_CONNECT`)** permission; the hidden `HID_HOST` profile proxy must warm up on the main Looper thread (handled by `DirectDualSenseBt.warmUp()`). Classic HID haptics do **not** rely on Android A2DP/Bluetooth audio profiles.
- **DS5_Bridge firmware quirks:** firmware `2.0.1` reports protocol `1.24` (client echoes firmware version; advertising `1.25` fails). When the controller sleeps, the adapter enumerates as `1209:db08` until woken.
- **Privacy:** temporary tablet accelerometer/gyroscope diagnostic code (`TabletVibrationSensorMonitor`) has been completely removed from release builds.

## Known WIP / Next Steps

- Tune full-band haptics crackling/jitter (3.7–8.5 ms worst-case scheduler lateness) and confirm physical feel of companion Weapon/Vibration trigger modes.
- Finish clean no-trace A/B latency verification with DS5 identity preserved.
- Complete remaining player/route ownership (WP-P1), hardware mic route/marker validation (WP-M1), fake-clock policy tests (WP-N1), automatic `BLUETOOTH_CONNECT` prompt, and cross-platform parity validation (Windows V2 Qt, Linux, Steam Deck, OnePlus 12).

## Credits

- Based on [Artemis Android](https://github.com/ClassicOldSong/moonlight-android) and paired with [Apollo Extended](https://github.com/Taveszfito/Apollo-Extended/releases) ([Windows client](https://github.com/Taveszfito/moonlight-extended)).
- Android wireless HID reference: **Idkiamaguy645** / [CloudPad-Android-Dualsense-Wireless](https://github.com/TechAntohere/CloudPad-Android-Dualsense-Wireless).
- Companion bulk protocol reference: [SundayMoments/DS5_Bridge](https://github.com/SundayMoments/DS5_Bridge).
