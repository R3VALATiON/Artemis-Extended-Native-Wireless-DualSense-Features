# Artemis Android — personal development/testing builds

**Unofficial personal development/testing preview maintained by R3VALATiON.**

This fork and its builds are independent experimental work. They are not official releases of the original Artemis Android, its Extended fork, Moonlight or Sunshine. No affiliation with, approval by, or endorsement from the upstream maintainers is implied.

Features may be incomplete, unstable or unverified. Build/test status applies only to the exact revision identified with each artifact. Please report fork-specific issues to this personal fork; do not attribute its changes or regressions to the original projects.

Upstream authors retain credit and their original licence terms. These builds are for personal development and testing, not a production-ready release.

## Build labels

Every workflow run, downloaded artifact and build notice is labelled **Personal Development / Testing Preview — UNOFFICIAL**. Future release descriptions must repeat this disclaimer and be marked as pre-releases.

## Current release

- **v31.0.0 — Danish** (experimental pre-release): [release notes, assets and SHA-256](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.0) · tag `v31.0.0` → commit `c01eb54d` on branch `wp-n1-traffic`. Notes copy: [releases/v31.0.0-danish.md](releases/v31.0.0-danish.md).
- Android: versionName `31.0.0-danish`, versionCode `60`, minSdk 21, targetSdk 34. Package `com.r3valation.artemis.dualsense.noirdebug`, label **Artemis DS Personal Test** (installs beside official Artemis). Standard build: `AB_MODE=""` (no A/B overrides), built with `:app:assembleNonRoot_gameDebug`.
- Assets (debug-signed APK splits, each 44–61 MB, plus `SHA256SUMS.txt`): `arm64-v8a` 44,943,279 bytes, SHA-256 `d615c2970a363edf878894fe3a7d19f0a86607bc205ebfdd1ddfa775b7659f71`; `armeabi-v7a` 42,170,187 bytes, SHA-256 `67794b81de6dcafe376a546721c8ab04b207f4529dba8b9280dda5a4c0e2f988`; `x86` 54,719,135 bytes, SHA-256 `73dbadf3c810e7a41d2f2e2deb9108a0405e1df2cf76abf234ebc66651ea0e0a`; `x86_64` 61,428,027 bytes, SHA-256 `3876b06191c19df5979a88ad758813d5a28a18b7af49d1313589322fb5b46f14`. No release keystore is configured.
- Earlier builds: [v30.0.0 — Churro](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v30.0.0) ([notes](releases/v30.0.0-churro.md)), [v20.2.9](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.9) and older releases on the releases page. Older notes are kept as history under `releases/`.

## Current validation (v31.0.0)

- Unit tests (`testNonRoot_gameDebugUnitTest`): at the tag, **89 run, 85 passed**; the 4 failures were the stale Robolectric tests (`LayoutInflationTest` 1/1, `ProfilesNavigationTest` 2/3, `StartupTest` 1/11). Follow-up test-only commit `6f003c75` (after the tag; APK unchanged) repaired them to match the current Material 3 UI: **89 run, 89 passed, 0 failures** (log: `artemis-context/audit/wp-android-unit-tests-green-2026-12-30.md`).
- Galaxy Tab S6 SM-T860 (Android 13, `arm64-v8a`, tablet muted while testing) — end-to-end run of the same sheet code as this tag:
  - Sign-in: **Sign in with Browser (Passkey Ready)** → owner completed PSN sign-in with a passkey in the browser Custom Tab → toolbar ✓ captured the redirect → tokens exchanged, 2 consoles enumerated (Steve's PS5, Jimmy's PS5), LAN discovery matched 2 consoles.
  - Chooser: tapped Steve's PS5 → bottom sheet opened fully expanded on its own: `192.168.2.242 · found on your Wi-Fi`, pairing `Automatic over PSN · no code needed`.
  - **Connect over PSN**: `Connecting / holepunch_se…` → `Console / holepunch` → logcat `>> Punched hole for data connection!` and `holepunch NAT traversal ready — opening media stream…` → PS5 Home screen streamed. No 8-digit code entered. Activity log: "Starting PSN Remote Play session for Steve's PS5 (no 8-digit code needed)…".
  - Re-opened the sheet: pairing now `Registered · key saved on this device` (auto-registration persisted).
  - **Connect over Local IP** from the PSN sheet streamed over the LAN immediately; Remote Play (LAN) screen listed Steve's PS5 as `PS5 · Ready` / `Registered` and Connect & Stream started without a PIN.
- OnePlus 15 (Android 16, `arm64-v8a`) — earlier smoke test on the same Remote Play code: PSN screen populated, chooser `Connect over Local IP` → stream rendered (`1920x1080` profile, decoder `1920x1088`, heartbeat replies); Back returned cleanly; no crash or link error in logcat.
- Pending: hardware confirmation of the WP-A1 DualSense audio-bridge fixes with a controller attached (USB dongle, Direct Bluetooth, HCI); clean no-trace latency comparison for PSN Internet and Local IP Remote Play on this build.

## Build environment

- Gradle 8.13 needs **JDK 23** (`JAVA_HOME` → JDK 23); Android Studio's bundled Java 25 fails at configuration time.
- `ANDROID_HOME` → Android SDK; `./gradlew.bat --no-daemon :app:assembleNonRoot_gameDebug`.

## Development branch

Active implementation: [wp-n1-traffic](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/wp-n1-traffic). This default branch carries the front-page documentation. Earlier prepared implementation: [feature/native-dualsense-adaptive](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/feature/native-dualsense-adaptive).

Native PCM and bandwidth control require the matching personal Artemis/Apollo pair. An upstream binary must not be described as the matching personal build.

## Original project

[Upstream Extended source](https://github.com/Taveszfito/Artemis-Extended-Native-Wireless-DualSense-Features). Original authors, acknowledgements and licences remain intact. No upstream pull request is part of this work.
