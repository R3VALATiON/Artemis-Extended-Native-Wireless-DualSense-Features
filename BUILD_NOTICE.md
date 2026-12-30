# Personal development and testing build

**Unofficial personal development/testing preview maintained by R3VALATiON.**

This fork and its builds are independent experimental work. They are not official releases of the original Artemis Android, its Extended fork, Moonlight or Sunshine. No affiliation with, approval by, or endorsement from the upstream maintainers is implied.

Features may be incomplete, unstable or unverified. Build/test status applies only to the exact revision identified with each artifact. Please report fork-specific issues to this personal fork; do not attribute its changes or regressions to the original projects.

Upstream authors retain credit and their original licence terms. These builds are for personal development and testing, not a production-ready release.

## Licences and source availability

This repository is distributed under **GPL-3.0** (`LICENSE.txt`). The native Remote Play library links **Chiaki-NG**, which is **AGPL-3.0-only with the OpenSSL exception**, and a locally patched **libcurl** (MIT-like curl licence). Verbatim licence texts and the component-to-licence map are in [`LICENSES/README.md`](LICENSES/README.md). Chiaki-NG is fetched at build time (not vendored); its exact upstream revisions and our patches are in [`third-party/chiaki-ng/`](third-party/chiaki-ng/README.md). Each release carrying a Remote Play APK also attaches `chiaki-ng-75b4612-artemis-source.tar.gz` — the corresponding source of those exact native libraries — on the same release page as the binaries.
