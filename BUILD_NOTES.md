# Artemis Android — personal development/testing builds

**Unofficial personal development/testing preview maintained by R3VALATiON.**

This fork and its builds are independent experimental work. They are not official releases of the original Artemis Android, its Extended fork, Moonlight or Sunshine. No affiliation with, approval by, or endorsement from the upstream maintainers is implied.

Features may be incomplete, unstable or unverified. Build/test status applies only to the exact revision identified with each artifact. Please report fork-specific issues to this personal fork; do not attribute its changes or regressions to the original projects.

Upstream authors retain credit and their original licence terms. These builds are for personal development and testing, not a production-ready release.

## Build labels

Every workflow run, downloaded artifact and build notice is labelled **Personal Development / Testing Preview — UNOFFICIAL**. Future release descriptions must repeat this disclaimer and be marked as pre-releases.

## Current release

- **v31.1.2 — Eclair hotfix** (experimental pre-release): [release notes, assets and SHA-256](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.2) ([notes copy](releases/v31.1.2-eclair.md)) · tag `v31.1.2` → branch `wp-n1-traffic` tip at release time: the grid long-press context menus (PcView computer menu and AppView app menu) and the controller-shortcut capture prompt now use rounded Material 3 dialogs; fixes rotated Book Cover Keyboard touchpad pointer motion on Galaxy Tab S6 (SM-T860). Carries forward v31.1.1 (unified Material 3 dialogs, mojibake repair), v31.1.0 (Eclair) and v31.0.1 (Danish hotfix) unchanged.
- Android: versionName `31.1.2-eclair`, versionCode `64`, minSdk 21, targetSdk 34. Package `com.r3valation.artemis.dualsense.noirdebug`, label **Artemis DS Personal Test** (installs beside official Artemis). Standard build: `AB_MODE=""` (no A/B overrides), built with `:app:assembleNonRoot_gameDebug`.
- Assets (debug-signed APK splits, 42–61 MB, plus `SHA256SUMS.txt`): `arm64-v8a` 44,986,511 bytes, SHA-256 `A2256A95044DC36E656399250D7319D9B1AA0945701938578D121E2FC5C8055B`; `armeabi-v7a` 42,213,299 bytes, SHA-256 `2E9F91EBE46526E528E04AD52D79ED885A387C839D59747A4A4A6680DAB87BEB`; `x86` 54,762,362 bytes, SHA-256 `A010E4509A6633DFAD798A8A9A243135C219B7876AE5FD7AE3D639FFCD12D66D`; `x86_64` 61,471,446 bytes, SHA-256 `DE1D592E1A80C03C43B914DCF5401FF381D0D70B6C9DE92DF2A4FF7EA04FBA44`. No release keystore is configured. Corresponding source: `chiaki-ng-75b4612-artemis-source.tar.gz` (unchanged from v31.1.0; 47,528,324 bytes, SHA-256 `bdb169e714f65db6eb7ef42488564ed21089b2dd8055316babece62a833f00ed`).
- Earlier builds: [v31.1.1 — Eclair hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.1) ([notes](releases/v31.1.1-eclair.md)), [v31.1.0 — Eclair](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.1.0) ([notes](releases/v31.1.0-eclair.md)), [v31.0.1 — Danish hotfix](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.1) ([notes](releases/v31.0.1-danish.md)), [v31.0.0 — Danish](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v31.0.0) ([notes](releases/v31.0.0-danish.md)), [v30.0.0 — Churro](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v30.0.0) ([notes](releases/v30.0.0-churro.md)), [v20.2.9](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.9) and older releases on the releases page. Older notes are kept as history under `releases/`.

## Current validation (v31.1.2)

- Unit tests (`testNonRoot_gameDebugUnitTest`): **31 suites, 196 tests, 0 failures, 0 errors, 0 skipped** (adds `TabletTrackpadAxisFixTest`). Log: `artemis-context/logs/v3112-release-build.log`.
- Build: `clean :app:testNonRoot_gameDebugUnitTest :app:assembleNonRoot_gameDebug` on JDK 23 → BUILD SUCCESSFUL; four ABI APKs, versionCode 64 / `31.1.2-eclair`, label Artemis DS Personal Test, native-code arm64-v8a (log: `artemis-context/logs/v3112-release-build.log`).
- Galaxy Tab S6 SM-T860 (Android 16, arm64-v8a, installed `Artemis-v31.1.2-eclair-arm64-v8a-debug.apk`, 44,986,511 bytes, SHA-256 `a2256a95…5c8055b`, `adb install -r -t` → Success):
  - `dumpsys package` → versionCode 64, versionName `31.1.2-eclair`.
  - Visual checks on the same source immediately before the version bump: PcView long-press **Steve-PC** → rounded Material 3 "Steve-PC - Online" dialog (actions + Cancel); AppView long-press **Desktop** → rounded Material 3 "Desktop" dialog (actions + Cancel); **View Details** → rounded Material 3 details dialog with Help + tonal OK; Settings → Gamepad → Advanced → **Quick Menu shortcut** capture prompt → rounded Material 3 dialog ("Set Quick Menu shortcut", message, tonal Cancel), dismissed; checkbox restored to off.
  - Exact v31.1.2 asset after the tablet display woke: PcView home and long-press **Steve-PC** -> rounded Material 3 "Steve-PC - Online" dialog (item list without Resume/Quit Session entries because the process was reinstalled by `adb install -r`); Cancel dismissed. Evidence: `artemis-context/validation/v31.1.2-eclair/07-final-apk-pcview.png` and `08-final-apk-pcview-context-material.png`.
  - PC stream via Sunshine (live desktop): Quick Menu → Advanced Menu → Select Mouse mode / Server Commands pages render; **Quit Session** returned to the app list cleanly; no `FATAL`.
  - Touchpad axis remap (`TabletTrackpadAxisFix`): 3 unit tests pass; the physical Book Cover Keyboard touchpad was not re-tested by automation after the patch — please confirm on the tablet.
- Not validated: the physical Book Cover Keyboard touchpad direction after the axis patch (unit tests pass); non-arm64 ABIs were not installed; Windows/Linux/Steam Deck clients were not rebuilt.
- Evidence: `artemis-context/validation/v31.1.2-eclair/` and `artemis-context/logs/`.

## v31.1.1 validation (archived)

- Unit tests (`testNonRoot_gameDebugUnitTest`): **30 suites, 193 tests, 0 failures, 0 errors, 0 skipped**. Log: `artemis-context/logs/ui-dialog-tests.log`.
- Build: `:app:assembleNonRoot_gameDebug` on JDK 23 → BUILD SUCCESSFUL; four ABI APKs, versionCode 63 / `31.1.1-eclair`, label Artemis DS Personal Test, native-code arm64-v8a (log: `artemis-context/logs/v3111-release-assemble.log`).
- Galaxy Tab S6 SM-T860 (Android 16, `arm64-v8a`, installed `Artemis-v31.1.1-eclair-arm64-v8a-debug.apk`, 44,984,009 bytes, SHA-256 `0831953f…3d6104e`, `adb install -r -t` → Success):
  - `dumpsys package` → versionCode 63, versionName `31.1.1-eclair`; launched PcView → Streaming Settings; no crash.
  - Material 3 dialog verification: **Video codec** (rounded radio list, Cancel + tonal OK; selecting H.264 applied immediately and updated the summary, restored Auto), **Custom bitrate** (rounded EditText dialog with underlined field + keyboard, Cancel), **Adjust analog stick deadzone** (rounded dialog, 5% label + Material slider, Cancel), **Reset Layout** confirm (rounded message dialog, No / tonal Yes, No dismissed).
  - **Connect over PSN** → `AMediaCodec started (video/hevc …)` → `StreamConnection successfully received streaminfo` → `Video decoder output format changed: 1920x1088` → live PS5 Home screen; **Back** opened the Material 3 disconnect dialog and **Disconnect** returned to the console list and PcView; no `FATAL` lines.
- **Not validated:** dialogs that only appear inside an active PC Moonlight stream (game-menu quick dialogs, key capture, on-screen-control warnings) were compiled and unit-tested but not visually exercised in a live PC stream; non-arm64 ABIs were not installed; Windows/Linux/Steam Deck clients were not rebuilt.
- Evidence: `artemis-context/validation/v31.1.1-eclair/` (screenshots + VALIDATION.md) and `artemis-context/logs/`.

## v31.1.0 validation (archived)

- Unit tests (`testNonRoot_gameDebugUnitTest`): **30 suites, 193 tests, 0 failures, 0 errors, 0 skipped** (includes `KeystoreSecretVaultTest` ×7, `UsbCapabilitiesTest` ×9, `UsbPublicApiBoundaryTest` ×5, `DualSenseUsbRouteSelectorTest`, `Ps5VideoCodecTest` ×7). Log: `artemis-context/logs/v311-full-unit.log`.
- Build: `:app:assembleNonRoot_gameDebug` on JDK 23 → BUILD SUCCESSFUL; four ABI APKs, versionCode 62 / `31.1.0-eclair`, label Artemis DS Personal Test, native-code arm64-v8a (log: `artemis-context/logs/v311-release-assemble.log`).
- Galaxy Tab S6 SM-T860 (Android 16, `arm64-v8a`, installed `Artemis-v31.1.0-eclair-arm64-v8a-debug.apk`, 44,983,791 bytes, SHA-256 `ec1adfd4…0feb93e`, `adb install -r -t` → Success):
  - `dumpsys package` → versionCode 62, versionName `31.1.0-eclair`; launched PcView, no crash.
  - **Connect over PSN** → `AMediaCodec started (video/hevc [omx.qcom.video.decoder.hevc] 1920x1080@60fps, ll-tier=0)` → `StreamConnection successfully received streaminfo` → `Video decoder output format changed: 1920x1088` → live PS5 Home screen; no `fdsan` / `FATAL` lines.
  - Back → dialog → Disconnect (checkbox unticked) → console list; back → PcView; no crash.
- Same-code test build before the version bump (arm64, rebuilt with the curl fix, pid unchanged across the run):
  - **4/4 consecutive PSN connects** in one process, each `video/hevc` + decoder output 1920x1088 + heartbeats, zero `fdsan`/`Fatal signal`/`Abort message` lines and no process restart (pre-fix build aborted repeatedly).
  - **HOME → resume** on the H.265 session: `Primed recreated decoder with 92 bytes of cached parameter sets`, `requesting IDR frame`, `Video decoder output format changed: 1920x1088` → live video.
  - **Vault migration:** first launch after the IV fix logged `Migrated Moonlight client key to the Android Keystore vault` with no encryption warning; cold restart (`force-stop` → PcView) logged no load/decrypt errors, did not migrate a second time, and the paired-PC poll still worked. (A raw read-back of the app-private key through adb was blocked by the harness safety layer; not retried.)
  - Codec preference restored to Auto (`Auto · used for the next PS5 Remote Play session` screenshot).
- **Not validated:** USB pad diagnostics / route preference on hardware (no DualSense attached); a fresh Moonlight pairing/login with the sealed key; hardware-backed attestation; non-arm64 ABIs on device; Windows/Linux/Steam Deck clients. PSN holepunch can still occasionally fail in chiaki's certificate-chain recovery (`Network error`) or stall; retry works.
- Evidence: `artemis-context/validation/v31.1.0-eclair/` (5 screenshots + VALIDATION.md), `artemis-context/implementation/WP-F1-status.md`, `WP-A2-status.md`, `WP-A1-status.md`, and `artemis-context/logs/`.

## v31.0.1 validation (archived)

- Unit tests (`testNonRoot_gameDebugUnitTest`): **26 suites, 163 tests, 0 failures, 0 errors, 0 skipped**, including `Ps5VideoCodecTest` (7 cases). Log: `artemis-context/logs/codec-full-unit.log`.
- Build: `:app:assembleNonRoot_gameDebug` on JDK 23 → BUILD SUCCESSFUL; four ABI APKs, versionCode 61 / `31.0.1-danish` (log: `artemis-context/logs/codec-release-assemble.log`).
- Galaxy Tab S6 SM-T860 (Android 16, `arm64-v8a`, installed `Artemis-v31.0.1-danish-arm64-v8a-debug.apk`, 44,970,199 bytes, SHA-256 `7146a59a…d5d4d58`, `adb install -r -t` → Success):
  - Streaming Settings shows the divider + **PC streaming** heading (title + subtitle), the **PS5 streaming** heading with the *Remote Play video* group → **Video codec** row, and the **App** heading with its UI Settings / Misc groups. Settings search `codec` keeps the PC *Change codec settings* and PS5 *Video codec* sections and hides App.
  - **Video codec** dialog lists Auto / H.265 (HEVC) / H.264 (AVC); picking H.264 then H.265 updates the row summary and persists; Auto restored as default.
  - **H.264** on Connect over PSN: `AMediaCodec started (video/avc [omx.qcom.video.decoder.avc] 1920x1080@60fps, ll-tier=0)` → `Video decoder output format changed: 1920x1088` → heartbeat replies → live PS5 Home screen with virtual controller.
  - **H.265** on Remote Play (LAN) → Steve's PS5 (Registered) → Connect & Stream: `AMediaCodec started (video/hevc [omx.qcom.video.decoder.hevc] 1920x1080@60fps, ll-tier=0)` → live video.
  - **HOME → resume** on the H.265 session: `Primed recreated decoder with 92 bytes of cached parameter sets`, `requesting IDR frame`, `Video decoder output format changed: 1920x1088`, heartbeats continue, live video.
  - **Back during stream** shows "Disconnect from Steve's PS5?" with unchecked **Put console to sleep**; Disconnect without ticking returns to the console list and leaves the console Ready. (Ticked behaviour → PS5 `620 Server Standby` was verified on the same dialog in the pre-release build; logic unchanged in this build.)
  - Auto was restored after testing and the installed v31.0.1 build streamed again with `video/hevc` (Auto → hardware HEVC) and live video, then disconnected cleanly.
  - Note: one PSN connect attempt during this test run crashed in `fdsan: attempted to close file descriptor` inside `libchiaki-jni.so` during holepunch; the app restarted and the next retry connected normally. This intermittent PSN-connect crash is a pre-existing, tracked open item.
- Evidence: `artemis-context/validation/v31.0.1-danish/` (12 screenshots) + this file; the full log list is in `artemis-context/implementation/RELEASE_CHECKLIST.md`.

## v31.0.0 validation (archived)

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
