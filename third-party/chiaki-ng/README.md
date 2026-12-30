# Chiaki-NG sources used by Remote Play

Chiaki-NG is **AGPL-3.0-only with the OpenSSL exception** — the full text is in
[`../../LICENSES/AGPL-3.0-only-OpenSSL.txt`](../../LICENSES/AGPL-3.0-only-OpenSSL.txt).
The Android app is GPL-3.0. The native library `libchiaki-jni.so` combines
app-side code (this repository) with Chiaki-NG and a locally patched libcurl.

The upstream source is **not duplicated in git history** (it is ~90 MB with
its submodules). Instead this directory pins it exactly:

| Piece | Upstream | Pinned revision | Licence |
| --- | --- | --- | --- |
| Chiaki-NG | https://github.com/chiaki-ng/chiaki-ng | `75b46121e5dc667fad7de253c823a439a94b1316` (2026-12-19) | AGPL-3.0-only + OpenSSL exception |
| libcurl (submodule `third-party/curl`) | https://github.com/curl/curl | `75a2079d5c28debb2eaa848ca9430f1fe0d7844c` | curl licence (MIT-like), `curl-COPYING.txt` |
| gf-complete | submodule `third-party/gf-complete` | `fa54a4670a5705c84abf6c24b92b0cd479625478` | BSD-style |
| Jerasure | submodule `third-party/jerasure` | `505ccb4bc69eee8d7ea40a6089a056b99671134f` | BSD-3-Clause |
| nanopb | submodule `third-party/nanopb` | `160d4f09e5fabb2b66aa2dea32d4f38ace2c4b3f` | zlib |
| json-c (extra deps tree) | https://github.com/json-c/json-c | `b4c371fa0cbc4dcbaccc359ce9e957a22988fb34` | MIT |
| miniUPnP source, `miniupnpc` used (extra deps tree) | https://github.com/miniupnp/miniupnp | `b55145ec095652289a59c33603f3abafee898273` | BSD-3-Clause |

`app/src/main/jni/CMakeLists.txt` reads `CHIAKI_ROOT` (the chiaki-ng checkout)
and `CHIAKI_DEPS_ROOT` (json-c + miniupnp). The workspace default is
`artemis-context/external/chiaki-ng` and `.../chiaki-deps`; override them with
environment variables `CHIAKI_ROOT` / `CHIAKI_DEPS_ROOT` or Gradle properties
`-PCHIAKI_ROOT=... -PCHIAKI_DEPS_ROOT=...`.

## Local patches (our modifications)

Apply in this order on a clean pinned checkout:

1. [`patches/chiaki-ng-artemis-android.patch`](patches/chiaki-ng-artemis-android.patch)
   (`lib/src/aia_openssl.c`, `lib/src/remote/holepunch.c`, `lib/src/session.c`):
   - Android CA trust: load the system CA bundle (`CURL_CA_BUNDLE` /
     `SSL_CERT_FILE`) into an OpenSSL memory BIO instead of relying on stdio
     paths that Android builds lack;
   - use the same CA bundle for the AIA fetch inside the PSN holepunch
     WebSocket handshake;
   - always emit the `REGIST` event after a successful automatic registration
     so the Android side can save the console key (previously only when
     `auto_regist` was already set).
2. [`patches/curl-artemis-android.patch`](patches/curl-artemis-android.patch)
   (`lib/asyn-thread.c`, `lib/url.c`, `lib/vtls/openssl.c`):
   - pick up `CURL_CA_BUNDLE` / `SSL_CERT_FILE` as the default CA file;
   - load the CA file through a memory BIO when OpenSSL is built with
     `OPENSSL_NO_STDIO`, and ignore duplicate-certificate errors from
     `X509_STORE_add_cert`.
   - backport the CVE-2025-0665 eventfd double-close fix from curl
     `ff5091aa9f73802e894b1cbdf24ab84e103200e2`: only close the threaded
     resolver wakeup eventfd in `destroy_thread_sync_data()` when
     `USE_EVENTFD` is not defined. Without this, Android's `fdsan` aborts the
     app when libcurl tears down a connection while opening a PSN holepunch
     session on 64-bit ABIs.

The app-side integration (JNI wrapper, `chiaki_video_decoder.c`,
`chiaki_audio_output.cpp`, `chiaki_jni.c`, certificate pin handling, decoder
re-prime + IDR request on resume) lives in this repository and is therefore
GPL-3.0 source available at every tag.

## Fetching the exact source

From the repository root:

```powershell
pwsh third-party/chiaki-ng/fetch-sources.ps1 -Dest C:\src\artemis-chiaki
./gradlew.bat :app:assembleNonRoot_gameDebug `
  -PCHIAKI_ROOT=C:/src/artemis-chiaki/chiaki-ng `
  -PCHIAKI_DEPS_ROOT=C:/src/artemis-chiaki/chiaki-deps
```

The script clones the pinned commits, initialises the four needed submodules
(`curl`, `gf-complete`, `jerasure`, `nanopb`), clones json-c and miniUPnP into
`chiaki-deps/`, and applies both patches above.

Every GitHub release that ships a Remote Play APK also attaches
`chiaki-ng-75b4612-artemis-source.tar.gz`: a snapshot of these exact sources
(Chiaki-NG tree with its `third-party/curl` working tree, `chiaki-deps`, the
patches and this README), downloadable from the same release page as the APK
to satisfy AGPLv3 §6.

## Licences of the extra dependencies

The upstream licence files remain inside the respective source trees
(`COPYING`, `LICENSES/`, `LICENSE`, `COPYING`). The relevant AGPL and curl
texts are also copied to `LICENSES/` at the repository root for convenience.
