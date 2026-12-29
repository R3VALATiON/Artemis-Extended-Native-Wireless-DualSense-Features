# Artemis Android — personal development/testing builds

**Unofficial personal development/testing preview maintained by R3VALATiON.**

This fork and its builds are independent experimental work. They are not official releases of the original Artemis Android, its Extended fork, Moonlight or Sunshine. No affiliation with, approval by, or endorsement from the upstream maintainers is implied.

Features may be incomplete, unstable or unverified. Build/test status applies only to the exact revision identified with each artifact. Please report fork-specific issues to this personal fork; do not attribute its changes or regressions to the original projects.

Upstream authors retain credit and their original licence terms. These builds are for personal development and testing, not a production-ready release.

## Build labels

Every workflow run, downloaded artifact and build notice is labelled **Personal Development / Testing Preview — UNOFFICIAL**. Future release descriptions must repeat this disclaimer and be marked as pre-releases.

## Current release

- **v30.0.0 — Churro** (experimental pre-release): [release notes, assets and SHA-256](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v30.0.0) · tag `v30.0.0` → commit `4418def9` on branch `wp-n1-traffic`. Notes copy: [releases/v30.0.0-churro.md](releases/v30.0.0-churro.md).
- Android: versionName `30.0.0-churro`, versionCode `59`, minSdk 21, targetSdk 34. Package `com.r3valation.artemis.dualsense.noirdebug`, label **Artemis DS Personal Test** (installs beside official Artemis).
- Assets: debug-signed APK splits for `arm64-v8a` (44,921,609 bytes; SHA-256 `7c5a25552f5dde1def13b4bce70db3ed3d0c7da4521c69332fe1533689c509b2`), `armeabi-v7a` (42,148,525 bytes), `x86` (54,697,477 bytes), `x86_64` (61,406,355 bytes), plus `SHA256SUMS.txt`. No release keystore is configured.
- Earlier builds: [v20.2.9](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/releases/tag/v20.2.9) and older releases on the releases page. Older notes are kept as history under `releases/`.

## Current validation (v30.0.0)

- Unit tests (`testNonRoot_gameDebugUnitTest`): **89 run, 85 passed**. The 4 failures are the pre-existing Robolectric baseline (`LayoutInflationTest` 1/1, `ProfilesNavigationTest` 2/3, `StartupTest` 1/11) — no new failures.
- On-device smoke test (OnePlus 15, Android 16, `arm64-v8a` APK): installed and launched; PSN session active, 2 linked consoles listed, LAN discovery matched 1; tapped Steve's PS5 → chooser showed local IP `192.168.2.242` and "Registered (PSN key saved)" → **Connect over Local IP** → stream started (`1920x1080` profile, decoder `1920x1088`, heartbeat replies) and rendered with the virtual controller; Back returned cleanly; no crash or link error in logcat.
- Browser PSN sign-in through the Custom Tab was exercised on device earlier on this branch.
- Pending: hardware confirmation of the WP-A1 DualSense audio-bridge fixes with a controller attached (USB dongle, Direct Bluetooth, HCI), and a fresh PSN Internet (holepunch) streaming run on this exact build.

## Build environment

- Gradle 8.13 needs **JDK 23** (`JAVA_HOME` → JDK 23); Android Studio's bundled Java 25 fails at configuration time.
- `ANDROID_HOME` → Android SDK; `./gradlew.bat --no-daemon :app:assembleNonRoot_gameDebug`.

## Development branch

Active implementation: [wp-n1-traffic](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/wp-n1-traffic). This default branch carries the front-page documentation. Earlier prepared implementation: [feature/native-dualsense-adaptive](https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features/tree/feature/native-dualsense-adaptive).

Native PCM and bandwidth control require the matching personal Artemis/Apollo pair. An upstream binary must not be described as the matching personal build.

## Original project

[Upstream Extended source](https://github.com/Taveszfito/Artemis-Extended-Native-Wireless-DualSense-Features). Original authors, acknowledgements and licences remain intact. No upstream pull request is part of this work.
