/*
 * SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
 *
 * JNI wrapper for Chiaki-NG native library.
 * - Real Chiaki-NG local PIN registration (UDP 9295 probe + TCP 9295 RPCrypt
 *   encrypted HTTP/1.1 registration) for com.limelight.remoteplay.LocalRegistClient.
 * - Safe JNI entry points for com.limelight.RemotePlayInternetActivity while
 *   full PSN RUDP holepunch/streaming is integrated.
 */

#include <jni.h>
#include <android/log.h>
#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <poll.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/types.h>
#include <unistd.h>

#include <openssl/rand.h>

#include "chiaki_rpcrypt.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ChiakiJNI", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "ChiakiJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ChiakiJNI", __VA_ARGS__)

#define REGIST_PORT_STR "9295"
#define REGIST_PORT_NUM 9295
#define REGIST_INNER_HEADER_OFF 0x1e0
#define REGIST_UDP_ATTEMPTS 3
#define REGIST_UDP_TIMEOUT_MS 600
#define REGIST_UDP_SLEEP_US 100000
#define REGIST_TCP_CONNECT_TIMEOUT_MS 8000
#define REGIST_TCP_IO_TIMEOUT_SEC 10
#define REGIST_MAX_HTTP_HEADER_BYTES 16384
#define REGIST_MAX_HTTP_BODY_BYTES 16384

/* ------------------------------------------------------------------ */
/* Helpers                                                            */
/* ------------------------------------------------------------------ */

static void secure_zero(void *ptr, size_t len) {
    volatile uint8_t *p = (volatile uint8_t *)ptr;
    while (len--) {
        *p++ = 0;
    }
}

static void set_sockaddr_port(struct sockaddr *sa, uint16_t port_net) {
    if (sa->sa_family == AF_INET) {
        ((struct sockaddr_in *)sa)->sin_port = port_net;
    } else if (sa->sa_family == AF_INET6) {
        ((struct sockaddr_in6 *)sa)->sin6_port = port_net;
    }
}

static int base64_encode_buf(const uint8_t *in, size_t in_len, char *out, size_t out_cap) {
    static const char b64[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    size_t needed = ((in_len + 2) / 3) * 4 + 1;
    if (out_cap < needed) {
        return -1;
    }
    size_t j = 0;
    for (size_t i = 0; i < in_len; i += 3) {
        uint32_t v = ((uint32_t)in[i]) << 16;
        if (i + 1 < in_len) v |= ((uint32_t)in[i + 1]) << 8;
        if (i + 2 < in_len) v |= (uint32_t)in[i + 2];

        out[j++] = b64[(v >> 18) & 0x3f];
        out[j++] = b64[(v >> 12) & 0x3f];
        out[j++] = (i + 1 < in_len) ? b64[(v >> 6) & 0x3f] : '=';
        out[j++] = (i + 2 < in_len) ? b64[v & 0x3f] : '=';
    }
    out[j] = '\0';
    return (int)j;
}

static int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static bool hex_decode(const char *hex, uint8_t *out, size_t out_cap, size_t *out_len) {
    size_t len = strlen(hex);
    if (len == 0 || (len % 2) != 0 || (len / 2) > out_cap) {
        return false;
    }
    for (size_t i = 0; i < len; i += 2) {
        int hi = hex_nibble(hex[i]);
        int lo = hex_nibble(hex[i + 1]);
        if (hi < 0 || lo < 0) {
            return false;
        }
        out[i / 2] = (uint8_t)((hi << 4) | lo);
    }
    *out_len = len / 2;
    return true;
}

static void hex_encode_lower(const uint8_t *in, size_t in_len, char *out, size_t out_cap) {
    static const char hex[] = "0123456789abcdef";
    if (out_cap < in_len * 2 + 1) {
        if (out_cap > 0) out[0] = '\0';
        return;
    }
    for (size_t i = 0; i < in_len; i++) {
        out[i * 2] = hex[(in[i] >> 4) & 0x0f];
        out[i * 2 + 1] = hex[in[i] & 0x0f];
    }
    out[in_len * 2] = '\0';
}

static char *trim_ascii(char *s) {
    while (*s && (*s == ' ' || *s == '\t' || *s == '\r' || *s == '\n')) {
        s++;
    }
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == ' ' || s[len - 1] == '\t' || s[len - 1] == '\r' || s[len - 1] == '\n')) {
        s[--len] = '\0';
    }
    return s;
}

static const char *regist_request_path(ChiakiTarget target) {
    if (chiaki_target_is_ps5(target)) {
        return "/sie/ps5/rp/sess/rgst";
    }
    if (target < CHIAKI_TARGET_PS4_10) {
        return "/sce/rp/regist";
    }
    return "/sie/ps4/rp/sess/rgst";
}

static const char *regist_rp_version(ChiakiTarget target) {
    if (chiaki_target_is_ps5(target)) {
        return "1.0";
    }
    if (target == CHIAKI_TARGET_PS4_10) {
        return "10.0";
    }
    if (target == CHIAKI_TARGET_PS4_9) {
        return "9.0";
    }
    if (target == CHIAKI_TARGET_PS4_8) {
        return "8.0";
    }
    return "10.0";
}

static bool send_all(int sock, const uint8_t *buf, size_t len) {
    size_t total = 0;
    while (total < len) {
        ssize_t n;
        do {
            n = send(sock, buf + total, len - total, MSG_NOSIGNAL);
        } while (n < 0 && errno == EINTR);
        if (n <= 0) {
            return false;
        }
        total += (size_t)n;
    }
    return true;
}

static int connect_tcp_with_timeout(const struct sockaddr *addr, socklen_t addr_len, int timeout_ms, int *err_out) {
    int sock = socket(addr->sa_family, SOCK_STREAM, IPPROTO_TCP);
    if (sock < 0) {
        *err_out = errno;
        return -1;
    }

    int flags = fcntl(sock, F_GETFL, 0);
    if (flags < 0 || fcntl(sock, F_SETFL, flags | O_NONBLOCK) < 0) {
        *err_out = errno;
        close(sock);
        return -1;
    }

    int rc = connect(sock, addr, addr_len);
    if (rc < 0 && errno != EINPROGRESS) {
        *err_out = errno;
        close(sock);
        return -1;
    }

    if (rc < 0) {
        struct pollfd pfd;
        pfd.fd = sock;
        pfd.events = POLLOUT;
        pfd.revents = 0;

        int pr;
        do {
            pr = poll(&pfd, 1, timeout_ms);
        } while (pr < 0 && errno == EINTR);

        if (pr == 0) {
            *err_out = ETIMEDOUT;
            close(sock);
            return -1;
        }
        if (pr < 0) {
            *err_out = errno;
            close(sock);
            return -1;
        }

        int so_err = 0;
        socklen_t so_len = sizeof(so_err);
        if (getsockopt(sock, SOL_SOCKET, SO_ERROR, &so_err, &so_len) < 0) {
            *err_out = errno;
            close(sock);
            return -1;
        }
        if (so_err != 0) {
            *err_out = so_err;
            close(sock);
            return -1;
        }
    }

    if (fcntl(sock, F_SETFL, flags) < 0) {
        *err_out = errno;
        close(sock);
        return -1;
    }

    struct timeval tv;
    tv.tv_sec = REGIST_TCP_IO_TIMEOUT_SEC;
    tv.tv_usec = 0;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    *err_out = 0;
    return sock;
}

static bool probe_udp_regist(const struct sockaddr *target_addr, socklen_t target_len,
                             ChiakiTarget target, struct sockaddr_storage *reply_addr,
                             socklen_t *reply_len) {
    bool is_ps5 = chiaki_target_is_ps5(target);
    const char *src_pkt = is_ps5 ? "SRC3" : "SRC2";
    const char *res_prefix = is_ps5 ? "RES3" : "RES2";

    int sock = socket(target_addr->sa_family, SOCK_DGRAM, IPPROTO_UDP);
    if (sock < 0) {
        LOGW("UDP 9295 probe socket creation failed: %s", strerror(errno));
        return false;
    }

    bool matched = false;
    for (int attempt = 0; attempt < REGIST_UDP_ATTEMPTS && !matched; attempt++) {
        ssize_t sent = sendto(sock, src_pkt, 5, 0, target_addr, target_len);
        if (sent != 5) {
            LOGW("UDP 9295 probe send attempt %d failed: %s", attempt + 1, strerror(errno));
            continue;
        }

        struct pollfd pfd;
        pfd.fd = sock;
        pfd.events = POLLIN;
        pfd.revents = 0;

        int pr;
        do {
            pr = poll(&pfd, 1, REGIST_UDP_TIMEOUT_MS);
        } while (pr < 0 && errno == EINTR);

        if (pr > 0 && (pfd.revents & POLLIN)) {
            uint8_t rbuf[256];
            struct sockaddr_storage from_addr;
            socklen_t from_len = sizeof(from_addr);
            ssize_t n = recvfrom(sock, rbuf, sizeof(rbuf) - 1, 0,
                                 (struct sockaddr *)&from_addr, &from_len);
            if (n >= 4 && memcmp(rbuf, res_prefix, 4) == 0) {
                LOGI("UDP 9295 probe received %s on attempt %d", res_prefix, attempt + 1);
                if (reply_addr != NULL && reply_len != NULL) {
                    memcpy(reply_addr, &from_addr, from_len);
                    set_sockaddr_port((struct sockaddr *)reply_addr, htons(REGIST_PORT_NUM));
                    *reply_len = from_len;
                }
                matched = true;
            }
        }
    }

    close(sock);
    if (matched) {
        usleep(REGIST_UDP_SLEEP_US);
    } else {
        LOGW("UDP 9295 probe received no %s reply after %d attempts; continuing to TCP 9295",
             res_prefix, REGIST_UDP_ATTEMPTS);
    }
    return matched;
}

static jobject create_local_regist_result(JNIEnv *env,
                                          jboolean ok,
                                          const char *error,
                                          const char *nickname,
                                          const char *server_mac,
                                          const char *regist_key_hex,
                                          const char *rp_key_b64,
                                          jint rp_key_type,
                                          jint target) {
    jclass cls = (*env)->FindClass(env, "com/limelight/remoteplay/LocalRegistClient$RegistResult");
    if (cls == NULL) {
        LOGE("Failed to find LocalRegistClient$RegistResult");
        return NULL;
    }

    jmethodID ctor = (*env)->GetMethodID(
        env, cls, "<init>",
        "(ZLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;II)V");
    if (ctor == NULL) {
        LOGE("Failed to find LocalRegistClient$RegistResult constructor");
        (*env)->DeleteLocalRef(env, cls);
        return NULL;
    }

    jstring j_err = error ? (*env)->NewStringUTF(env, error) : NULL;
    jstring j_nick = nickname ? (*env)->NewStringUTF(env, nickname) : NULL;
    jstring j_mac = server_mac ? (*env)->NewStringUTF(env, server_mac) : NULL;
    jstring j_rkey = regist_key_hex ? (*env)->NewStringUTF(env, regist_key_hex) : NULL;
    jstring j_rpkey = rp_key_b64 ? (*env)->NewStringUTF(env, rp_key_b64) : NULL;

    jobject obj = (*env)->NewObject(
        env, cls, ctor,
        ok, j_err, j_nick, j_mac, j_rkey, j_rpkey, rp_key_type, target);

    if (j_err) (*env)->DeleteLocalRef(env, j_err);
    if (j_nick) (*env)->DeleteLocalRef(env, j_nick);
    if (j_mac) (*env)->DeleteLocalRef(env, j_mac);
    if (j_rkey) (*env)->DeleteLocalRef(env, j_rkey);
    if (j_rpkey) (*env)->DeleteLocalRef(env, j_rpkey);
    (*env)->DeleteLocalRef(env, cls);
    return obj;
}

static jobject create_local_regist_error(JNIEnv *env, const char *error, jint target) {
    return create_local_regist_result(env, JNI_FALSE, error, NULL, NULL, NULL, NULL, 0, target);
}

/* ------------------------------------------------------------------ */
/* JNI: LocalRegistClient.registerLocalNative                         */
/* ------------------------------------------------------------------ */

JNIEXPORT jobject JNICALL
Java_com_limelight_remoteplay_LocalRegistClient_registerLocalNative(
    JNIEnv *env,
    jclass clazz,
    jstring jHost,
    jint jTarget,
    jbyteArray jPsnAccountId,
    jint jPin) {
    (void)clazz;

    if (jHost == NULL) {
        return create_local_regist_error(env, "Host address is required", jTarget);
    }
    if (jPsnAccountId == NULL) {
        return create_local_regist_error(env, "PSN Account ID bytes are required", jTarget);
    }
    if (jPin < 0 || jPin > 99999999) {
        return create_local_regist_error(env, "PIN must be an 8-digit number (00000000-99999999)", jTarget);
    }

    jsize account_len = (*env)->GetArrayLength(env, jPsnAccountId);
    if (account_len != 8) {
        return create_local_regist_error(env, "PSN Account ID must decode to exactly 8 bytes", jTarget);
    }

    const char *host_utf = (*env)->GetStringUTFChars(env, jHost, NULL);
    if (host_utf == NULL) {
        return create_local_regist_error(env, "Failed to read host address", jTarget);
    }

    char host[256];
    size_t host_len = strlen(host_utf);
    if (host_len == 0 || host_len >= sizeof(host)) {
        (*env)->ReleaseStringUTFChars(env, jHost, host_utf);
        return create_local_regist_error(env, "Host address is empty or too long", jTarget);
    }
    memcpy(host, host_utf, host_len + 1);
    (*env)->ReleaseStringUTFChars(env, jHost, host_utf);

    uint8_t psn_account_id[8];
    (*env)->GetByteArrayRegion(env, jPsnAccountId, 0, 8, (jbyte *)psn_account_id);
    if ((*env)->ExceptionCheck(env)) {
        secure_zero(psn_account_id, sizeof(psn_account_id));
        return NULL;
    }

    ChiakiTarget target = (ChiakiTarget)jTarget;
    uint32_t pin = (uint32_t)jPin;

    /* Sensitive buffers that must be wiped before exit */
    ChiakiRPCrypt rpcrypt;
    uint8_t ambassador[CHIAKI_RPCRYPT_KEY_SIZE];
    uint8_t aeropause[CHIAKI_RPCRYPT_KEY_SIZE];
    uint8_t payload[0x400];
    char account_id_b64[24];
    char request_header[512];
    uint8_t *http_buf = NULL;
    size_t http_buf_cap = REGIST_MAX_HTTP_HEADER_BYTES + REGIST_MAX_HTTP_BODY_BYTES + 1;
    uint8_t *body_dec = NULL;
    size_t body_dec_len = 0;

    char nickname[128] = { 0 };
    char server_mac[32] = { 0 };
    char regist_key_hex[64] = { 0 };
    char rp_key_b64[48] = { 0 };
    int rp_key_type = 0;
    char err_buf[256] = { 0 };

    memset(&rpcrypt, 0, sizeof(rpcrypt));
    memset(ambassador, 0, sizeof(ambassador));
    memset(aeropause, 0, sizeof(aeropause));
    memset(payload, 0, sizeof(payload));
    memset(account_id_b64, 0, sizeof(account_id_b64));
    memset(request_header, 0, sizeof(request_header));

    int tcp_sock = -1;
    struct addrinfo *addrinfos = NULL;
    jobject result_obj = NULL;

    /* Resolve host:9295 */
    struct addrinfo hints;
    memset(&hints, 0, sizeof(hints));
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_family = strchr(host, ':') != NULL ? AF_INET6 : AF_UNSPEC;

    int gai_rc = getaddrinfo(host, REGIST_PORT_STR, &hints, &addrinfos);
    if (gai_rc != 0 || addrinfos == NULL) {
        snprintf(err_buf, sizeof(err_buf), "Failed to resolve host %s: %s", host, gai_strerror(gai_rc));
        LOGE("%s", err_buf);
        goto fail;
    }

    struct sockaddr_storage resolved_addr;
    socklen_t resolved_len = 0;
    memset(&resolved_addr, 0, sizeof(resolved_addr));
    for (struct addrinfo *ai = addrinfos; ai != NULL; ai = ai->ai_next) {
        if ((ai->ai_family == AF_INET || ai->ai_family == AF_INET6) &&
            ai->ai_addrlen <= sizeof(resolved_addr)) {
            memcpy(&resolved_addr, ai->ai_addr, ai->ai_addrlen);
            resolved_len = (socklen_t)ai->ai_addrlen;
            break;
        }
    }
    if (resolved_len == 0) {
        snprintf(err_buf, sizeof(err_buf), "No supported IPv4/IPv6 address found for %s", host);
        LOGE("%s", err_buf);
        goto fail;
    }

    /* Step 1: UDP 9295 discovery poke */
    struct sockaddr_storage connect_addr = resolved_addr;
    socklen_t connect_len = resolved_len;
    set_sockaddr_port((struct sockaddr *)&connect_addr, htons(REGIST_PORT_NUM));

    struct sockaddr_storage udp_reply_addr;
    socklen_t udp_reply_len = sizeof(udp_reply_addr);
    if (probe_udp_regist((const struct sockaddr *)&connect_addr, connect_len, target,
                         &udp_reply_addr, &udp_reply_len)) {
        connect_addr = udp_reply_addr;
        connect_len = udp_reply_len;
    }

    /* Step 2: Generate random ambassador + 0x1e0 payload header and encrypt inner payload */
    if (RAND_bytes(ambassador, (int)sizeof(ambassador)) != 1 ||
        RAND_bytes(payload, REGIST_INNER_HEADER_OFF) != 1) {
        snprintf(err_buf, sizeof(err_buf), "Failed to generate cryptographic random bytes");
        LOGE("%s", err_buf);
        goto fail;
    }

    if (target < CHIAKI_TARGET_PS4_10) {
        chiaki_rpcrypt_init_regist_ps4_pre10(&rpcrypt, ambassador, pin);
        chiaki_rpcrypt_aeropause_ps4_pre10(payload + 0x11c, rpcrypt.ambassador);
    } else {
        size_t key_0_off = (size_t)(payload[0x18D] & 0x1F);
        size_t key_1_off = (size_t)(payload[0] >> 3);

        ChiakiErrorCode err = chiaki_rpcrypt_init_regist(&rpcrypt, target, ambassador, key_0_off, pin);
        if (err != CHIAKI_ERR_SUCCESS) {
            snprintf(err_buf, sizeof(err_buf), "Failed to initialize RPCrypt registration state");
            LOGE("%s", err_buf);
            goto fail;
        }
        err = chiaki_rpcrypt_aeropause(target, key_1_off, aeropause, rpcrypt.ambassador);
        if (err != CHIAKI_ERR_SUCCESS) {
            snprintf(err_buf, sizeof(err_buf), "Failed to compute RPCrypt aeropause");
            LOGE("%s", err_buf);
            goto fail;
        }
        /* Match chiaki-ng regist.c:203-204 exact wire offsets */
        memcpy(payload + 0xc7, aeropause + 8, 8);
        memcpy(payload + 0x191, aeropause, 8);
    }

    if (base64_encode_buf(psn_account_id, sizeof(psn_account_id), account_id_b64, sizeof(account_id_b64)) < 0) {
        snprintf(err_buf, sizeof(err_buf), "Failed to Base64-encode PSN Account ID");
        LOGE("%s", err_buf);
        goto fail;
    }

    const char *client_type_str = (target < CHIAKI_TARGET_PS4_10)
        ? "Windows"
        : "dabfa2ec873de5839bee8d3f4c0239c4282c07c25c6077a2931afcf0adc0d34f";

    int inner_len = snprintf(
        (char *)(payload + REGIST_INNER_HEADER_OFF),
        sizeof(payload) - REGIST_INNER_HEADER_OFF,
        "Client-Type: %s\r\n"
        "Np-AccountId: %s\r\n",
        client_type_str,
        account_id_b64);
    if (inner_len <= 0 || (size_t)inner_len >= sizeof(payload) - REGIST_INNER_HEADER_OFF) {
        snprintf(err_buf, sizeof(err_buf), "Failed to format registration inner payload");
        LOGE("%s", err_buf);
        goto fail;
    }

    if (chiaki_rpcrypt_encrypt(&rpcrypt, 0,
                               payload + REGIST_INNER_HEADER_OFF,
                               payload + REGIST_INNER_HEADER_OFF,
                               (size_t)inner_len) != CHIAKI_ERR_SUCCESS) {
        snprintf(err_buf, sizeof(err_buf), "Failed to encrypt registration payload");
        LOGE("%s", err_buf);
        goto fail;
    }

    size_t payload_size = REGIST_INNER_HEADER_OFF + (size_t)inner_len;

    /* Connect TCP 9295 */
    int conn_errno = 0;
    tcp_sock = connect_tcp_with_timeout((const struct sockaddr *)&connect_addr, connect_len,
                                        REGIST_TCP_CONNECT_TIMEOUT_MS, &conn_errno);
    if (tcp_sock < 0) {
        if (conn_errno == ECONNREFUSED) {
            snprintf(err_buf, sizeof(err_buf), "Connection refused on %s:9295", host);
        } else if (conn_errno == ETIMEDOUT) {
            snprintf(err_buf, sizeof(err_buf), "Connection timed out to %s:9295", host);
        } else {
            snprintf(err_buf, sizeof(err_buf), "TCP connect failed to %s:9295: %s", host, strerror(conn_errno));
        }
        LOGE("%s", err_buf);
        goto fail;
    }

    /* Determine local socket IP for HOST header (fallback to 10.0.2.15 like chiaki-ng) */
    char local_ip[INET6_ADDRSTRLEN] = "10.0.2.15";
    struct sockaddr_storage local_sa;
    socklen_t local_sa_len = sizeof(local_sa);
    if (getsockname(tcp_sock, (struct sockaddr *)&local_sa, &local_sa_len) == 0) {
        if (local_sa.ss_family == AF_INET) {
            inet_ntop(AF_INET, &((struct sockaddr_in *)&local_sa)->sin_addr, local_ip, sizeof(local_ip));
        } else if (local_sa.ss_family == AF_INET6) {
            inet_ntop(AF_INET6, &((struct sockaddr_in6 *)&local_sa)->sin6_addr, local_ip, sizeof(local_ip));
        }
    }

    /* Build HTTP/1.1 request header matching chiaki-ng regist.c:103-166 exact wire format */
    int hdr_len = 0;
    if (target >= CHIAKI_TARGET_PS4_9) {
        hdr_len = snprintf(
            request_header, sizeof(request_header),
            "POST %s HTTP/1.1\r\n HTTP/1.1\r\n"
            "HOST: %s\r\n"
            "User-Agent: remoteplay Windows\r\n"
            "Connection: close\r\n"
            "Content-Length: %zu\r\n"
            "RP-Version: %s\r\n"
            "\r\n",
            regist_request_path(target),
            local_ip,
            payload_size,
            regist_rp_version(target));
    } else {
        hdr_len = snprintf(
            request_header, sizeof(request_header),
            "POST %s HTTP/1.1\r\n HTTP/1.1\r\n"
            "HOST: %s\r\n"
            "User-Agent: remoteplay Windows\r\n"
            "Connection: close\r\n"
            "Content-Length: %zu\r\n"
            "\r\n",
            regist_request_path(target),
            local_ip,
            payload_size);
    }
    if (hdr_len <= 0 || (size_t)hdr_len >= sizeof(request_header)) {
        snprintf(err_buf, sizeof(err_buf), "Failed to format HTTP registration request header");
        LOGE("%s", err_buf);
        goto fail;
    }

    LOGI("Connected to %s:9295 (target=%d), sending registration request (%zu bytes payload)",
         host, (int)target, payload_size);

    if (!send_all(tcp_sock, (const uint8_t *)request_header, (size_t)hdr_len) ||
        !send_all(tcp_sock, payload, payload_size)) {
        int send_err = errno;
        if (send_err == EAGAIN || send_err == EWOULDBLOCK || send_err == ETIMEDOUT) {
            snprintf(err_buf, sizeof(err_buf), "Timed out sending registration request to %s:9295", host);
        } else {
            snprintf(err_buf, sizeof(err_buf), "Failed to send registration request: %s", strerror(send_err));
        }
        LOGE("%s", err_buf);
        goto fail;
    }

    /* Step 3: Read HTTP response headers until \r\n\r\n (max 16KB) */
    http_buf = (uint8_t *)malloc(http_buf_cap);
    if (http_buf == NULL) {
        snprintf(err_buf, sizeof(err_buf), "Out of memory allocating response buffer");
        goto fail;
    }

    size_t total_read = 0;
    size_t header_end = 0;
    bool found_header_end = false;

    while (!found_header_end) {
        if (total_read >= REGIST_MAX_HTTP_HEADER_BYTES) {
            snprintf(err_buf, sizeof(err_buf), "HTTP response header exceeded 16KB limit");
            LOGE("%s", err_buf);
            goto fail;
        }
        ssize_t n;
        do {
            n = recv(tcp_sock, http_buf + total_read, REGIST_MAX_HTTP_HEADER_BYTES - total_read, 0);
        } while (n < 0 && errno == EINTR);

        if (n < 0) {
            int recv_err = errno;
            if (recv_err == EAGAIN || recv_err == EWOULDBLOCK || recv_err == ETIMEDOUT) {
                snprintf(err_buf, sizeof(err_buf), "Timed out waiting for registration response from %s:9295", host);
            } else {
                snprintf(err_buf, sizeof(err_buf), "Failed to read registration response: %s", strerror(recv_err));
            }
            LOGE("%s", err_buf);
            goto fail;
        }
        if (n == 0) {
            snprintf(err_buf, sizeof(err_buf), "Console closed connection before sending HTTP response");
            LOGE("%s", err_buf);
            goto fail;
        }

        size_t scan_start = total_read >= 3 ? total_read - 3 : 0;
        total_read += (size_t)n;
        for (size_t i = scan_start; i + 3 < total_read; i++) {
            if (http_buf[i] == '\r' && http_buf[i + 1] == '\n' &&
                http_buf[i + 2] == '\r' && http_buf[i + 3] == '\n') {
                header_end = i + 4;
                found_header_end = true;
                break;
            }
        }
    }

    /* Parse status line and HTTP headers */
    char *hdr_copy = (char *)malloc(header_end + 1);
    if (hdr_copy == NULL) {
        snprintf(err_buf, sizeof(err_buf), "Out of memory parsing response headers");
        goto fail;
    }
    memcpy(hdr_copy, http_buf, header_end);
    hdr_copy[header_end] = '\0';

    int http_status = 0;
    bool has_content_length = false;
    size_t content_length = 0;
    char app_reason[64] = { 0 };

    char *saveptr = NULL;
    char *line = strtok_r(hdr_copy, "\n", &saveptr);
    if (line != NULL) {
        line = trim_ascii(line);
        if (strncasecmp(line, "HTTP/", 5) == 0) {
            const char *sp = strchr(line, ' ');
            if (sp != NULL) {
                http_status = (int)strtol(sp + 1, NULL, 10);
            }
        }
    }

    while ((line = strtok_r(NULL, "\n", &saveptr)) != NULL) {
        line = trim_ascii(line);
        if (line[0] == '\0') {
            continue;
        }
        char *colon = strchr(line, ':');
        if (colon == NULL) {
            continue;
        }
        *colon = '\0';
        char *k = trim_ascii(line);
        char *v = trim_ascii(colon + 1);
        if (strcasecmp(k, "Content-Length") == 0) {
            content_length = (size_t)strtoull(v, NULL, 10);
            has_content_length = true;
        } else if (strcasecmp(k, "RP-Application-Reason") == 0) {
            snprintf(app_reason, sizeof(app_reason), "%s", v);
        }
    }
    free(hdr_copy);

    if (http_status != 200) {
        if (app_reason[0] != '\0') {
            snprintf(err_buf, sizeof(err_buf), "HTTP %d (RP-Application-Reason: %s)", http_status, app_reason);
        } else {
            snprintf(err_buf, sizeof(err_buf), "HTTP %d", http_status);
        }
        LOGE("Registration rejected: %s", err_buf);
        goto fail;
    }

    if (has_content_length && content_length > REGIST_MAX_HTTP_BODY_BYTES) {
        snprintf(err_buf, sizeof(err_buf), "Registration response body too large (%zu bytes)", content_length);
        LOGE("%s", err_buf);
        goto fail;
    }

    /* Read remaining response body */
    size_t body_have = total_read - header_end;
    if (has_content_length) {
        while (body_have < content_length) {
            size_t want = content_length - body_have;
            ssize_t n;
            do {
                n = recv(tcp_sock, http_buf + header_end + body_have, want, 0);
            } while (n < 0 && errno == EINTR);
            if (n < 0) {
                int recv_err = errno;
                if (recv_err == EAGAIN || recv_err == EWOULDBLOCK || recv_err == ETIMEDOUT) {
                    snprintf(err_buf, sizeof(err_buf), "Timed out reading registration response body");
                } else {
                    snprintf(err_buf, sizeof(err_buf), "Failed reading registration response body: %s", strerror(recv_err));
                }
                LOGE("%s", err_buf);
                goto fail;
            }
            if (n == 0) {
                snprintf(err_buf, sizeof(err_buf), "Unexpected EOF reading registration response body");
                LOGE("%s", err_buf);
                goto fail;
            }
            body_have += (size_t)n;
        }
        body_dec_len = content_length;
    } else {
        while (body_have < REGIST_MAX_HTTP_BODY_BYTES) {
            ssize_t n;
            do {
                n = recv(tcp_sock, http_buf + header_end + body_have,
                         REGIST_MAX_HTTP_BODY_BYTES - body_have, 0);
            } while (n < 0 && errno == EINTR);
            if (n <= 0) {
                break;
            }
            body_have += (size_t)n;
        }
        body_dec_len = body_have;
    }

    if (body_dec_len == 0) {
        snprintf(err_buf, sizeof(err_buf), "Console returned empty registration response body");
        LOGE("%s", err_buf);
        goto fail;
    }

    body_dec = (uint8_t *)malloc(body_dec_len + 1);
    if (body_dec == NULL) {
        snprintf(err_buf, sizeof(err_buf), "Out of memory decrypting registration response");
        goto fail;
    }

    if (chiaki_rpcrypt_decrypt(&rpcrypt, 0, http_buf + header_end, body_dec, body_dec_len) != CHIAKI_ERR_SUCCESS) {
        snprintf(err_buf, sizeof(err_buf), "Failed to decrypt registration response body");
        LOGE("%s", err_buf);
        goto fail;
    }
    body_dec[body_dec_len] = '\0';

    /* Parse decrypted key: value\r\n lines (case-insensitive) */
    bool is_ps5 = chiaki_target_is_ps5(target);
    const char *key_regist = is_ps5 ? "PS5-RegistKey" : "PS4-RegistKey";
    const char *key_mac = is_ps5 ? "PS5-Mac" : "PS4-Mac";
    const char *key_nick = is_ps5 ? "PS5-Nickname" : "PS4-Nickname";

    bool found_regist_key = false;
    bool found_rp_key = false;
    bool found_mac = false;

    char *body_saveptr = NULL;
    char *bline = strtok_r((char *)body_dec, "\n", &body_saveptr);
    while (bline != NULL) {
        bline = trim_ascii(bline);
        if (bline[0] != '\0') {
            char *colon = strchr(bline, ':');
            if (colon != NULL) {
                *colon = '\0';
                char *k = trim_ascii(bline);
                char *v = trim_ascii(colon + 1);

                if (strcasecmp(k, key_nick) == 0 ||
                    strcasecmp(k, "PS5-Nickname") == 0 ||
                    strcasecmp(k, "PS4-Nickname") == 0) {
                    snprintf(nickname, sizeof(nickname), "%s", v);
                } else if (strcasecmp(k, key_regist) == 0 ||
                           strcasecmp(k, "PS5-RegistKey") == 0 ||
                           strcasecmp(k, "PS4-RegistKey") == 0) {
                    /* regist.c parses PS5/PS4-RegistKey as hex into up to 16 bytes;
                     * validate hex and return canonical lowercase hex string. */
                    uint8_t rk_raw[16];
                    size_t rk_len = 0;
                    if (hex_decode(v, rk_raw, sizeof(rk_raw), &rk_len) && rk_len > 0) {
                        hex_encode_lower(rk_raw, rk_len, regist_key_hex, sizeof(regist_key_hex));
                        found_regist_key = true;
                    }
                    secure_zero(rk_raw, sizeof(rk_raw));
                } else if (strcasecmp(k, "RP-Key") == 0) {
                    uint8_t rpk_raw[16];
                    size_t rpk_len = 0;
                    if (hex_decode(v, rpk_raw, sizeof(rpk_raw), &rpk_len) && rpk_len == 16) {
                        if (base64_encode_buf(rpk_raw, 16, rp_key_b64, sizeof(rp_key_b64)) > 0) {
                            found_rp_key = true;
                        }
                    }
                    secure_zero(rpk_raw, sizeof(rpk_raw));
                } else if (strcasecmp(k, "RP-KeyType") == 0) {
                    rp_key_type = (int)strtol(v, NULL, 0);
                } else if (strcasecmp(k, key_mac) == 0 ||
                           strcasecmp(k, "PS5-Mac") == 0 ||
                           strcasecmp(k, "PS4-Mac") == 0) {
                    uint8_t mac_raw[6];
                    size_t mac_len = 0;
                    if (hex_decode(v, mac_raw, sizeof(mac_raw), &mac_len) && mac_len == 6) {
                        snprintf(server_mac, sizeof(server_mac),
                                 "%02X:%02X:%02X:%02X:%02X:%02X",
                                 mac_raw[0], mac_raw[1], mac_raw[2],
                                 mac_raw[3], mac_raw[4], mac_raw[5]);
                        found_mac = true;
                    }
                }
            }
        }
        bline = strtok_r(NULL, "\n", &body_saveptr);
    }

    if (!found_regist_key || !found_rp_key) {
        snprintf(err_buf, sizeof(err_buf),
                 "Registration response could not be decrypted or was missing required keys (check PIN and console type)");
        LOGE("%s (foundRegistKey=%d, foundRpKey=%d, foundMac=%d)",
             err_buf, found_regist_key ? 1 : 0, found_rp_key ? 1 : 0, found_mac ? 1 : 0);
        goto fail;
    }

    LOGI("Local registration succeeded (nickname='%s', mac='%s', rpKeyType=%d, registKeyHexLen=%zu, rpKeyB64Len=%zu)",
         nickname, server_mac, rp_key_type, strlen(regist_key_hex), strlen(rp_key_b64));

    result_obj = create_local_regist_result(
        env,
        JNI_TRUE,
        NULL,
        nickname[0] ? nickname : NULL,
        server_mac[0] ? server_mac : NULL,
        regist_key_hex,
        rp_key_b64,
        (jint)rp_key_type,
        jTarget);
    goto cleanup;

fail:
    if (err_buf[0] == '\0') {
        snprintf(err_buf, sizeof(err_buf), "Local registration failed");
    }
    result_obj = create_local_regist_error(env, err_buf, jTarget);

cleanup:
    if (tcp_sock >= 0) {
        close(tcp_sock);
    }
    if (addrinfos != NULL) {
        freeaddrinfo(addrinfos);
    }
    if (body_dec != NULL) {
        secure_zero(body_dec, body_dec_len + 1);
        free(body_dec);
    }
    if (http_buf != NULL) {
        secure_zero(http_buf, http_buf_cap);
        free(http_buf);
    }
    secure_zero(psn_account_id, sizeof(psn_account_id));
    secure_zero(&rpcrypt, sizeof(rpcrypt));
    secure_zero(ambassador, sizeof(ambassador));
    secure_zero(aeropause, sizeof(aeropause));
    secure_zero(payload, sizeof(payload));
    secure_zero(account_id_b64, sizeof(account_id_b64));
    secure_zero(request_header, sizeof(request_header));
    secure_zero(regist_key_hex, sizeof(regist_key_hex));
    secure_zero(rp_key_b64, sizeof(rp_key_b64));

    return result_obj;
}

/* ------------------------------------------------------------------ */
/* Legacy RemotePlayInternetActivity JNI stubs (kept intact)          */
/* ------------------------------------------------------------------ */

static pthread_mutex_t g_state_lock = PTHREAD_MUTEX_INITIALIZER;
static char *g_psn_access_token = NULL;
static bool g_lib_initialized = false;

static void store_psn_token_locked(const char *token) {
    if (g_psn_access_token != NULL) {
        secure_zero(g_psn_access_token, strlen(g_psn_access_token));
        free(g_psn_access_token);
        g_psn_access_token = NULL;
    }
    if (token != NULL && token[0] != '\0') {
        size_t len = strlen(token);
        g_psn_access_token = (char *)malloc(len + 1);
        if (g_psn_access_token != NULL) {
            memcpy(g_psn_access_token, token, len + 1);
        }
    }
}

JNIEXPORT jobject JNICALL
Java_com_limelight_RemotePlayInternetActivity_registerPsnHolepunch(JNIEnv *env, jobject obj) {
    (void)obj;

    bool has_token = false;
    pthread_mutex_lock(&g_state_lock);
    has_token = (g_psn_access_token != NULL && g_psn_access_token[0] != '\0');
    pthread_mutex_unlock(&g_state_lock);

    const char *msg = has_token
        ? "PSN token received, but native Chiaki-NG RUDP holepunch registration is still WIP (stub library loaded)."
        : "No PSN access token provided, and native Chiaki-NG RUDP holepunch registration is still WIP.";

    LOGI("registerPsnHolepunch (stub): %s", msg);

    jclass result_class = (*env)->FindClass(env, "com/limelight/RemotePlayInternetActivity$RegistResult");
    if (result_class == NULL) {
        LOGE("Failed to find RemotePlayInternetActivity$RegistResult");
        return NULL;
    }

    jmethodID result_ctor = (*env)->GetMethodID(env, result_class, "<init>",
        "(ZLjava/lang/String;[B[B[BLjava/lang/String;)V");
    if (result_ctor == NULL) {
        LOGE("Failed to find RegistResult constructor");
        (*env)->DeleteLocalRef(env, result_class);
        return NULL;
    }

    jstring error_str = (*env)->NewStringUTF(env, msg);
    if (error_str == NULL) {
        (*env)->DeleteLocalRef(env, result_class);
        return NULL;
    }

    jobject result = (*env)->NewObject(env, result_class, result_ctor,
        JNI_FALSE, error_str, NULL, NULL, NULL, NULL);

    (*env)->DeleteLocalRef(env, error_str);
    (*env)->DeleteLocalRef(env, result_class);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_limelight_RemotePlayInternetActivity_establishSessionNative(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    LOGI("establishSessionNative (stub): native Chiaki-NG session transport is not wired yet");
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_limelight_RemotePlayInternetActivity_stopSessionNative(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    LOGI("stopSessionNative (stub)");
}

JNIEXPORT void JNICALL
Java_com_limelight_RemotePlayInternetActivity_setPsnAccessToken(JNIEnv *env, jobject obj, jstring token) {
    (void)obj;
    if (token == NULL) {
        pthread_mutex_lock(&g_state_lock);
        store_psn_token_locked(NULL);
        pthread_mutex_unlock(&g_state_lock);
        LOGI("Cleared cached PSN access token");
        return;
    }

    const char *utf = (*env)->GetStringUTFChars(env, token, NULL);
    if (utf == NULL) {
        LOGE("Failed to read PSN access token string in JNI");
        return;
    }

    pthread_mutex_lock(&g_state_lock);
    store_psn_token_locked(utf);
    pthread_mutex_unlock(&g_state_lock);

    (*env)->ReleaseStringUTFChars(env, token, utf);
    LOGI("PSN access token stored");
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    g_lib_initialized = true;
    LOGI("Chiaki JNI library loaded (local regist + OpenSSL rpcrypt enabled, initialized=%d)",
         g_lib_initialized ? 1 : 0);
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    pthread_mutex_lock(&g_state_lock);
    store_psn_token_locked(NULL);
    g_lib_initialized = false;
    pthread_mutex_unlock(&g_state_lock);
    LOGI("Chiaki JNI library unloaded");
}
