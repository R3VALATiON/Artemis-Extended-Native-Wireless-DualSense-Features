cmake_minimum_required(VERSION 3.22.1)

project(moonlight-helios)

# Import NDK modules
include(AndroidNdkModules)
android_ndk_import_module_cpufeatures()

# Define prebuilt static libraries using CMAKE_CURRENT_LIST_DIR and relative paths
# We use absolute paths for IMPORTED_LOCATION as required by CMake, but ensured they are quoted.
add_library(libopus STATIC IMPORTED GLOBAL)
set_target_properties(libopus PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/libopus/${ANDROID_ABI}/libopus.a"
)

add_library(libssl STATIC IMPORTED GLOBAL)
set_target_properties(libssl PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl/${ANDROID_ABI}/libssl.a"
)

add_library(libcrypto STATIC IMPORTED GLOBAL)
set_target_properties(libcrypto PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl/${ANDROID_ABI}/libcrypto.a"
)

# Main moonlight-core library
# Use relative paths to avoid issues with drive letters and spaces in Ninja on Windows
add_library(moonlight-core SHARED
    moonlight-core/moonlight-common-c/src/AudioStream.c
    moonlight-core/moonlight-common-c/src/ByteBuffer.c
    moonlight-core/moonlight-common-c/src/Connection.c
    moonlight-core/moonlight-common-c/src/ConnectionTester.c
    moonlight-core/control_stream_extended.c
    moonlight-core/moonlight-common-c/src/FakeCallbacks.c
    moonlight-core/moonlight-common-c/src/InputStream.c
    moonlight-core/moonlight-common-c/src/LinkedBlockingQueue.c
    moonlight-core/moonlight-common-c/src/Misc.c
    moonlight-core/moonlight-common-c/src/Platform.c
    moonlight-core/moonlight-common-c/src/PlatformCrypto.c
    moonlight-core/moonlight-common-c/src/PlatformSockets.c
    moonlight-core/moonlight-common-c/src/RtpAudioQueue.c
    moonlight-core/moonlight-common-c/src/RtpVideoQueue.c
    moonlight-core/moonlight-common-c/src/RtspConnection.c
    moonlight-core/moonlight-common-c/src/RtspParser.c
    moonlight-core/moonlight-common-c/src/SdpGenerator.c
    moonlight-core/moonlight-common-c/src/SimpleStun.c
    moonlight-core/moonlight-common-c/src/VideoDepacketizer.c
    moonlight-core/moonlight-common-c/src/VideoStream.c
    moonlight-core/moonlight-common-c/reedsolomon/rs.c
    moonlight-core/moonlight-common-c/enet/callbacks.c
    moonlight-core/moonlight-common-c/enet/compress.c
    moonlight-core/moonlight-common-c/enet/host.c
    moonlight-core/moonlight-common-c/enet/list.c
    moonlight-core/moonlight-common-c/enet/packet.c
    moonlight-core/moonlight-common-c/enet/peer.c
    moonlight-core/moonlight-common-c/enet/protocol.c
    moonlight-core/moonlight-common-c/enet/unix.c
    moonlight-core/moonlight-common-c/enet/win32.c
    moonlight-core/simplejni.c
    moonlight-core/callbacks.c
    moonlight-core/dualsense_iso.cpp
    moonlight-core/microphone_capture.cpp
    moonlight-core/minisdl.c
)

target_include_directories(moonlight-core PRIVATE
    moonlight-core/moonlight-common-c/enet/include
    moonlight-core/moonlight-common-c/reedsolomon
    moonlight-core/moonlight-common-c/src
    moonlight-core/libopus/include
    moonlight-core/openssl/include
)

target_compile_definitions(moonlight-core PRIVATE
    HAS_SOCKLEN_T=1
    LC_ANDROID
    HAVE_CLOCK_GETTIME=1
)

if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    target_compile_definitions(moonlight-core PRIVATE LC_DEBUG)
endif()

target_link_libraries(moonlight-core
    log
    libopus
    libssl
    libcrypto
    cpufeatures
)

# Force exclusion of static library symbols from export table
set_target_properties(moonlight-core PROPERTIES LINK_FLAGS "-Wl,--exclude-libs,ALL")

# Root-only evdev_reader
if(PRODUCT_FLAVOR STREQUAL "root")
    add_executable(evdev_reader evdev_reader/evdev_reader.c)
    target_link_libraries(evdev_reader log)
    # Package as .so for APK inclusion
    set_target_properties(evdev_reader PROPERTIES
        OUTPUT_NAME evdev_reader
        PREFIX "lib"
        SUFFIX ".so"
    )
endif()

# ------------------------------------------------------------------
# Chiaki-NG native library (Full libchiaki: PSN holepunch, PIN-less
# auto-registration, RUDP, Takion/Senkusha streaming, hardware video
# decode via AMediaCodec, Oboe audio output, and local PIN regist).
# ------------------------------------------------------------------
# Chiaki-NG is AGPL-3.0-only with the OpenSSL exception. Its source is NOT
# vendored in this repository; the exact upstream commit, the local patches and
# the fetch helper are documented in third-party/chiaki-ng/README.md and
# LICENSES/README.md. Override the locations with the CHIAKI_ROOT /
# CHIAKI_DEPS_ROOT environment variables or Gradle -P properties, e.g.
#   ./gradlew :app:assembleNonRoot_gameDebug -PCHIAKI_ROOT=C:/src/chiaki-ng
# The default keeps the original workspace-local checkout layout.
if(NOT CHIAKI_ROOT)
    if(DEFINED ENV{CHIAKI_ROOT} AND NOT "$ENV{CHIAKI_ROOT}" STREQUAL "")
        set(_chiaki_root_default "$ENV{CHIAKI_ROOT}")
    else()
        set(_chiaki_root_default "${CMAKE_CURRENT_LIST_DIR}/../../../../../../artemis-context/external/chiaki-ng")
    endif()
    set(CHIAKI_ROOT "${_chiaki_root_default}" CACHE PATH "Chiaki-NG source tree (AGPL-3.0-only with OpenSSL exception)")
endif()
if(NOT CHIAKI_DEPS_ROOT)
    if(DEFINED ENV{CHIAKI_DEPS_ROOT} AND NOT "$ENV{CHIAKI_DEPS_ROOT}" STREQUAL "")
        set(_chiaki_deps_default "$ENV{CHIAKI_DEPS_ROOT}")
    else()
        set(_chiaki_deps_default "${CMAKE_CURRENT_LIST_DIR}/../../../../../../artemis-context/external/chiaki-deps")
    endif()
    set(CHIAKI_DEPS_ROOT "${_chiaki_deps_default}" CACHE PATH "Chiaki-NG extra dependency source trees (json-c, miniupnpc)")
endif()
get_filename_component(CHIAKI_ROOT "${CHIAKI_ROOT}" ABSOLUTE)
get_filename_component(CHIAKI_DEPS_ROOT "${CHIAKI_DEPS_ROOT}" ABSOLUTE)

set(OPENSSL_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl/include" CACHE PATH "" FORCE)
set(OPENSSL_SSL_LIBRARY "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl/${ANDROID_ABI}/libssl.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_CRYPTO_LIBRARY "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl/${ANDROID_ABI}/libcrypto.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_ROOT_DIR "${CMAKE_CURRENT_LIST_DIR}/moonlight-core/openssl" CACHE PATH "" FORCE)
set(OPENSSL_USE_STATIC_LIBS TRUE CACHE BOOL "" FORCE)

if(NOT TARGET OpenSSL::Crypto)
    add_library(OpenSSL::Crypto STATIC IMPORTED GLOBAL)
    set_target_properties(OpenSSL::Crypto PROPERTIES
        IMPORTED_LOCATION "${OPENSSL_CRYPTO_LIBRARY}"
        INTERFACE_INCLUDE_DIRECTORIES "${OPENSSL_INCLUDE_DIR}"
    )
endif()
if(NOT TARGET OpenSSL::SSL)
    add_library(OpenSSL::SSL STATIC IMPORTED GLOBAL)
    set_target_properties(OpenSSL::SSL PROPERTIES
        IMPORTED_LOCATION "${OPENSSL_SSL_LIBRARY}"
        INTERFACE_INCLUDE_DIRECTORIES "${OPENSSL_INCLUDE_DIR}"
        INTERFACE_LINK_LIBRARIES "OpenSSL::Crypto"
    )
endif()

# nanopb
set(NANOPB_DIR "${CHIAKI_ROOT}/third-party/nanopb")
add_library(chiaki_nanopb STATIC
    "${NANOPB_DIR}/pb_common.c"
    "${NANOPB_DIR}/pb_decode.c"
    "${NANOPB_DIR}/pb_encode.c"
)
target_include_directories(chiaki_nanopb PUBLIC "${NANOPB_DIR}")
target_compile_definitions(chiaki_nanopb PUBLIC PB_C99_STATIC_ASSERT)

# gf-complete + jerasure (FEC for PlayStation video stream)
set(GF_DIR "${CHIAKI_ROOT}/third-party/gf-complete")
add_library(chiaki_gf_complete STATIC
    "${GF_DIR}/src/gf.c"
    "${GF_DIR}/src/gf_wgen.c"
    "${GF_DIR}/src/gf_w4.c"
    "${GF_DIR}/src/gf_w8.c"
    "${GF_DIR}/src/gf_w16.c"
    "${GF_DIR}/src/gf_w32.c"
    "${GF_DIR}/src/gf_w64.c"
    "${GF_DIR}/src/gf_w128.c"
    "${GF_DIR}/src/gf_rand.c"
    "${GF_DIR}/src/gf_general.c"
    "${GF_DIR}/src/gf_cpu.c"
)
target_include_directories(chiaki_gf_complete PUBLIC "${GF_DIR}/include")

set(JERASURE_DIR "${CHIAKI_ROOT}/third-party/jerasure")
add_library(chiaki_jerasure STATIC
    "${JERASURE_DIR}/src/galois.c"
    "${JERASURE_DIR}/src/jerasure.c"
    "${JERASURE_DIR}/src/reed_sol.c"
    "${JERASURE_DIR}/src/cauchy.c"
    "${JERASURE_DIR}/src/liberation.c"
)
target_include_directories(chiaki_jerasure PUBLIC "${JERASURE_DIR}/include")
target_link_libraries(chiaki_jerasure PUBLIC chiaki_gf_complete)

# json-c (static)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_STATIC_LIBS ON CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(DISABLE_EXTRA_LIBS ON CACHE BOOL "" FORCE)
add_subdirectory("${CHIAKI_DEPS_ROOT}/json-c" "${CMAKE_CURRENT_BINARY_DIR}/json-c" EXCLUDE_FROM_ALL)

# miniupnpc (static)
set(UPNPC_BUILD_STATIC ON CACHE BOOL "" FORCE)
set(UPNPC_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(UPNPC_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(UPNPC_BUILD_SAMPLE OFF CACHE BOOL "" FORCE)
set(UPNPC_NO_INSTALL ON CACHE BOOL "" FORCE)
add_subdirectory("${CHIAKI_DEPS_ROOT}/miniupnp/miniupnpc" "${CMAKE_CURRENT_BINARY_DIR}/miniupnpc" EXCLUDE_FROM_ALL)

# libcurl (static, OpenSSL + WebSockets, CA fallback via SSL_CERT_FILE)
set(BUILD_CURL_EXE OFF CACHE BOOL "" FORCE)
set(BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(CURL_DISABLE_INSTALL ON CACHE BOOL "" FORCE)
set(HTTP_ONLY ON CACHE BOOL "" FORCE)
set(ENABLE_WEBSOCKETS ON CACHE BOOL "" FORCE)
set(CURL_USE_OPENSSL ON CACHE BOOL "" FORCE)
set(CURL_CA_BUNDLE "none" CACHE STRING "" FORCE)
set(CURL_CA_PATH "none" CACHE STRING "" FORCE)
set(CURL_CA_FALLBACK ON CACHE BOOL "" FORCE)
set(CURL_USE_LIBPSL OFF CACHE BOOL "" FORCE)
set(CURL_USE_LIBIDN2 OFF CACHE BOOL "" FORCE)
set(CURL_BROTLI OFF CACHE BOOL "" FORCE)
set(CURL_ZSTD OFF CACHE BOOL "" FORCE)
set(USE_NGHTTP2 OFF CACHE BOOL "" FORCE)
set(CURL_DISABLE_LDAP ON CACHE BOOL "" FORCE)
set(CURL_DISABLE_LDAPS ON CACHE BOOL "" FORCE)
add_subdirectory("${CHIAKI_ROOT}/third-party/curl" "${CMAKE_CURRENT_BINARY_DIR}/curl" EXCLUDE_FROM_ALL)

# libchiaki core sources
set(CHIAKI_LIB_DIR "${CHIAKI_ROOT}/lib")
add_library(chiaki_core STATIC
    "${CHIAKI_LIB_DIR}/src/common.c"
    "${CHIAKI_LIB_DIR}/src/sock.c"
    "${CHIAKI_LIB_DIR}/src/session.c"
    "${CHIAKI_LIB_DIR}/src/thread.c"
    "${CHIAKI_LIB_DIR}/src/base64.c"
    "${CHIAKI_LIB_DIR}/src/http.c"
    "${CHIAKI_LIB_DIR}/src/log.c"
    "${CHIAKI_LIB_DIR}/src/ctrl.c"
    "${CHIAKI_LIB_DIR}/src/rpcrypt.c"
    "${CHIAKI_LIB_DIR}/src/takion.c"
    "${CHIAKI_LIB_DIR}/src/senkusha.c"
    "${CHIAKI_LIB_DIR}/src/streamconnection.c"
    "${CHIAKI_LIB_DIR}/src/ecdh.c"
    "${CHIAKI_LIB_DIR}/src/launchspec.c"
    "${CHIAKI_LIB_DIR}/src/random.c"
    "${CHIAKI_LIB_DIR}/src/gkcrypt.c"
    "${CHIAKI_LIB_DIR}/src/audio.c"
    "${CHIAKI_LIB_DIR}/src/audioreceiver.c"
    "${CHIAKI_LIB_DIR}/src/audiosender.c"
    "${CHIAKI_LIB_DIR}/src/videoreceiver.c"
    "${CHIAKI_LIB_DIR}/src/frameprocessor.c"
    "${CHIAKI_LIB_DIR}/src/packetstats.c"
    "${CHIAKI_LIB_DIR}/src/discovery.c"
    "${CHIAKI_LIB_DIR}/src/congestioncontrol.c"
    "${CHIAKI_LIB_DIR}/src/stoppipe.c"
    "${CHIAKI_LIB_DIR}/src/reorderqueue.c"
    "${CHIAKI_LIB_DIR}/src/discoveryservice.c"
    "${CHIAKI_LIB_DIR}/src/feedback.c"
    "${CHIAKI_LIB_DIR}/src/feedbacksender.c"
    "${CHIAKI_LIB_DIR}/src/controller.c"
    "${CHIAKI_LIB_DIR}/src/takionsendbuffer.c"
    "${CHIAKI_LIB_DIR}/src/time.c"
    "${CHIAKI_LIB_DIR}/src/fec.c"
    "${CHIAKI_LIB_DIR}/src/regist.c"
    "${CHIAKI_LIB_DIR}/src/opusdecoder.c"
    "${CHIAKI_LIB_DIR}/src/opusencoder.c"
    "${CHIAKI_LIB_DIR}/src/orientation.c"
    "${CHIAKI_LIB_DIR}/src/bitstream.c"
    "${CHIAKI_LIB_DIR}/src/aia.c"
    "${CHIAKI_LIB_DIR}/src/aia_openssl.c"
    "${CHIAKI_LIB_DIR}/src/remote/holepunch.c"
    "${CHIAKI_LIB_DIR}/src/remote/rudp.c"
    "${CHIAKI_LIB_DIR}/src/remote/rudpsendbuffer.c"
    chiaki_generated/takion.pb.c
    chiaki_ifaddrs_compat.c
)

target_include_directories(chiaki_core PUBLIC
    "${CHIAKI_LIB_DIR}/include"
    chiaki_generated/include
    chiaki_generated
    moonlight-core/libopus/include
    moonlight-core/openssl/include
    "${CHIAKI_DEPS_ROOT}"
    "${CHIAKI_DEPS_ROOT}/json-c"
    "${CMAKE_CURRENT_BINARY_DIR}/json-c"
    "${CHIAKI_DEPS_ROOT}/miniupnp/miniupnpc/include"
)

target_link_libraries(chiaki_core PUBLIC
    chiaki_nanopb
    chiaki_jerasure
    json-c
    libminiupnpc-static
    CURL::libcurl_static
    libopus
    OpenSSL::SSL
    OpenSSL::Crypto
    z
    m
)

add_library(chiaki-jni SHARED
    chiaki_jni_wrapper.c
    chiaki_video_decoder.c
    chiaki_audio_output.cpp
    chiaki_jni.c
)

target_include_directories(chiaki-jni PRIVATE
    moonlight-core/openssl/include
)

target_link_libraries(chiaki-jni
    chiaki_core
    mediandk
    OpenSLES
    log
    android
    dl
)

set_target_properties(chiaki-jni PROPERTIES LINK_FLAGS "-Wl,--exclude-libs,ALL")
