# Artemis Android — personal development/testing builds

**Unofficial personal development/testing preview maintained by R3VALATiON.**

This fork and its builds are independent experimental work. They are not official releases of the original Artemis Android, its Extended fork, Moonlight or Sunshine. No affiliation with, approval by, or endorsement from the upstream maintainers is implied.

Features may be incomplete, unstable or unverified. Build/test status applies only to the exact revision identified with each artifact. Please report fork-specific issues to this personal fork; do not attribute its changes or regressions to the original projects.

Upstream authors retain credit and their original licence terms. These builds are for personal development and testing, not a production-ready release.

## Build labels

Every workflow run, downloaded artifact and build notice is labelled **Personal Development / Testing Preview — UNOFFICIAL**. Future release descriptions must repeat this disclaimer and be marked as pre-releases.

## Current release

- **v31.0.0 — Danish** (experimental pre-release): [release notes, assets and SHA-256](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.0) · tag `v31.0.0` → branch `wp-n1-traffic` tip at release time (version bump, bottom-sheet redesign + expansion fix, review fixes, in-app credits screen). Notes copy: [releases/v31.0.0-danish.md](releases/v31.0.0-danish.md).
- Android: versionName `31.0.0-danish`, versionCode `60`, minSdk 21, targetSdk 34. Package `com.r3valation.artemis.dualsense.noirdebug`, label **Artemis DS Personal Test** (installs beside official Artemis). Standard build: `AB_MODE=""` (no A/B overrides), built with `:app:assembleNonRoot_gameDebug`.
- Assets (debug-signed APK splits, each 46–66 MB, plus `SHA256SUMS.txt`): `arm64-v8a` 49,433,485 bytes, SHA-256 `ab972727531ddf1c99437b3da6d44ba68ba7e41779efef1ae8a42790e3fafa6a`; `armeabi-v7a` 46,660,405 bytes, SHA-256 `6d815e0b5d2eab2761bcd20fb3ddeedcd40dd3670c8c1cf123313a93e0fe01c4`; `x86` 59,209,369 bytes, SHA-256 `b6e32d0d8d4ff58513cc8496b026566e1b7f4c6bc1f07eee19bb6a4f215de022`; `x86_64` 65,918,239 bytes, SHA-256 `bafbe0dbcd8fc0f48165c62e906af2c310262f0efb02db507ddfb145c0d854f3`. No release keystore is configured.
- Earlier builds: [v30.0.0 — Churro](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v30.0.0) ([notes](releases/v30.0.0-churro.md)), [v20.2.9](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.9) and older releases on the releases page. Older notes are kept as history under `releases/`.

## Current validation (v31.0.0)

- Unit tests (`testNonRoot_gameDebugUnitTest`): at the version bump, 89 run / 85 passed; the 4 failures were the stale Robolectric tests (`LayoutInflationTest` 1/1, `ProfilesNavigationTest` 2/3, `StartupTest` 1/11). Commit `6f003c75` repaired them to match the current Material 3 UI; tests were added with the review fixes. Final state: **25 suites, 156 tests, 0 failures, 0 errors, 0 skipped** (log: `artemis-context/audit/wp-android-unit-tests-green-2026-12-30.md`).
- Galaxy Tab S6 SM-T860 (Android 13, `arm64-v8a`, tablet muted while testing) — end-to-end run on the versionCode 60 build with the bottom-sheet fix (`1f00bce6`); the final rebuilt APK (SHA-256 `DDAB6AB0…E16D61`) was then re-installed and re-tested, see the last bullet:
  - Sign-in: **Sign in with Browser (Passkey Ready)** → owner completed PSN sign-in with a passkey in the browser Custom Tab → toolbar ✓ captured the redirect → tokens exchanged, 2 consoles enumerated (Steve's PS5, Jimmy's PS5), LAN discovery matched 2 consoles.
  - Chooser: tapped Steve's PS5 → bottom sheet opened fully expanded on its own: `192.168.2.242 · found on your Wi-Fi`, pairing `Automatic over PSN · no code needed`.
  - **Connect over PSN**: `Connecting / holepunch_se…` → `Console / holepunch` → logcat `>> Punched hole for data connection!` and `holepunch NAT traversal ready — opening media stream…` → PS5 Home screen streamed. No 8-digit code entered. Activity log: "Starting PSN Remote Play session for Steve's PS5 (no 8-digit code needed)…".
  - Re-opened the sheet: pairing now `Registered · key saved on this device` (auto-registration persisted).
  - **Connect over Local IP** from the PSN sheet streamed over the LAN immediately; Remote Play (LAN) screen listed Steve's PS5 as `PS5 · Ready` / `Registered` and Connect & Stream started without a PIN.
- Final rebuilt APK re-installed on the Galaxy Tab S6 (same versionCode 60 / `31.0.0-danish`, 49,428,914 bytes, `adb install -r -t` → Success). PSN sign-in persisted across reinstall (2 consoles, LAN matched 2); tapping Steve's PS5 opened the sheet **fully expanded with no swipe** (`Registered · key saved on this device`); **Connect over PSN** streamed the PS5 Home screen; **Connect over Local IP** streamed after the console was awake and the previous PSN session released. No `FATAL EXCEPTION` from the Artemis process. Note: a Local IP attempt while the console was asleep timed out (`Connection / Unknown`), and an immediate retry right after ending the PSN stream briefly reported `Remote is already in use`; retrying ~35 s later succeeded.
- Credits build re-installed on the Galaxy Tab S6 (same versionCode 60 / `31.0.0-danish`, 49,433,485 bytes, SHA-256 `ab972727…e3fafa6a`, `adb install -r -t` → Success). Settings → searched "credits" → **Credits & licenses** → screen rendered all groups and the footer notice, scrolled to the bottom, and **Open full credits and notices on GitHub** opened Brave and returned to the app with Back. No `FATAL EXCEPTION` from the Artemis process. Credits are also mirrored in the README Credits section on the default branch and `wp-n1-traffic`.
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
