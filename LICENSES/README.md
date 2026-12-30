# Licence texts and notices

This repository (the **Artemis DS Personal Test** / Artemis Extended Android fork) is
distributed under the **GNU General Public License, version 3 (GPL-3.0)**. The full,
verbatim licence text is the root [`LICENSE.txt`](../LICENSE.txt); an identical copy
is kept here as [`GPL-3.0.txt`](GPL-3.0.txt).

## What uses which licence

| Component | Where it lives | Licence | Licence text |
| --- | --- | --- | --- |
| This Android fork (app code, Java/Kotlin UI, native bridge, docs) | repository root, `app/` | GPL-3.0 | [`../LICENSE.txt`](../LICENSE.txt), [`GPL-3.0.txt`](GPL-3.0.txt) |
| Moonlight Android / moonlight-common-c (and its ENet, Reed–Solomon FEC parts) | `app/src/main/jni/moonlight-core/` | GPL-3.0 / MIT / BSD-style | licence files shipped with those sources (`moonlight-common-c/LICENSE.txt`, `moonlight-common-c/enet/LICENSE`) |
| **Chiaki-NG** (`libchiaki`) linked into `libchiaki-jni.so` for Remote Play | fetched at build time; not vendored | **AGPL-3.0-only with the OpenSSL exception** | [`AGPL-3.0-only-OpenSSL.txt`](AGPL-3.0-only-OpenSSL.txt) (verbatim upstream `LICENSES/AGPL-3.0-only-OpenSSL.txt`) |
| **libcurl** (locally patched copy used by Chiaki-NG) | fetched as Chiaki-NG submodule `third-party/curl` | curl licence (MIT-like) | [`curl-COPYING.txt`](curl-COPYING.txt) |
| JSON-C, miniUPnP (miniupnpc), nanopb, gf-complete, Jerasure, OpenSSL, Opus, zlib and others | build-time dependencies | their own upstream licences | licence files inside the respective source trees |

The in-app **Settings → Misc → Credits & licenses** screen and the README
Credits section reproduce the same attribution; the licence texts themselves
ship in this repository.

## AGPL-3.0 corresponding source for Remote Play

`libchiaki-jni.so` is a combined work of this GPL-3.0 app with Chiaki-NG
(AGPL-3.0-only, with the OpenSSL exception reproduced in
`LICENSES/AGPL-3.0-only-OpenSSL.txt`) and a locally modified libcurl.

- The exact upstream Chiaki-NG revision, submodule pins and the local patches
  applied to Chiaki-NG and curl are listed in
  [`../third-party/chiaki-ng/README.md`](../third-party/chiaki-ng/README.md);
  the patches themselves are in `third-party/chiaki-ng/patches/`.
- [`../third-party/chiaki-ng/fetch-sources.ps1`](../third-party/chiaki-ng/fetch-sources.ps1)
  fetches that exact upstream tree and applies the patches.
- Each release that ships an APK with Remote Play also carries a
  corresponding-source archive (`chiaki-ng-75b4612-artemis-source.tar.gz`)
  on its GitHub release page together with the binary assets, so the source is
  downloadable from the same place as the binaries (AGPLv3 §6, GPLv3 §6).
- The app-side part of the same binaries (including the Android video decoder
  and JNI glue) is the Git tag named in the release notes.

If you redistribute a build of this fork, keep these licence files and the
corresponding-source offer with it: you may not add restrictions on the
GPL-3.0 / AGPL-3.0 source, and modified versions must stay under the same
licences.
