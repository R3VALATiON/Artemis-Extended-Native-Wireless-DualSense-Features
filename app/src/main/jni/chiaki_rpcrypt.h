// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_RPCRYPT_H
#define CHIAKI_RPCRYPT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum
{
    CHIAKI_ERR_SUCCESS = 0,
    CHIAKI_ERR_UNKNOWN,
    CHIAKI_ERR_PARSE_ADDR,
    CHIAKI_ERR_THREAD,
    CHIAKI_ERR_MEMORY,
    CHIAKI_ERR_OVERFLOW,
    CHIAKI_ERR_NETWORK,
    CHIAKI_ERR_CONNECTION_REFUSED,
    CHIAKI_ERR_HOST_DOWN,
    CHIAKI_ERR_HOST_UNREACH,
    CHIAKI_ERR_DISCONNECTED,
    CHIAKI_ERR_INVALID_DATA,
    CHIAKI_ERR_BUF_TOO_SMALL,
    CHIAKI_ERR_MUTEX_LOCKED,
    CHIAKI_ERR_CANCELED,
    CHIAKI_ERR_TIMEOUT,
    CHIAKI_ERR_INVALID_RESPONSE,
    CHIAKI_ERR_INVALID_MAC,
    CHIAKI_ERR_UNINITIALIZED,
    CHIAKI_ERR_FEC_FAILED,
    CHIAKI_ERR_VERSION_MISMATCH,
    CHIAKI_ERR_HTTP_NONOK
} ChiakiErrorCode;

typedef enum
{
    CHIAKI_TARGET_PS4_UNKNOWN =       0,
    CHIAKI_TARGET_PS4_8 =           800,
    CHIAKI_TARGET_PS4_9 =           900,
    CHIAKI_TARGET_PS4_10 =         1000,
    CHIAKI_TARGET_PS5_UNKNOWN = 1000000,
    CHIAKI_TARGET_PS5_1 =       1000000,
    CHIAKI_TARGET_PS5_1_ALT =   1000100
} ChiakiTarget;

static inline bool chiaki_target_is_ps5(ChiakiTarget target)
{
    return target >= CHIAKI_TARGET_PS5_UNKNOWN;
}

#define CHIAKI_RPCRYPT_KEY_SIZE 0x10

typedef struct chiaki_rpcrypt_t
{
    ChiakiTarget target;
    uint8_t bright[CHIAKI_RPCRYPT_KEY_SIZE];
    uint8_t ambassador[CHIAKI_RPCRYPT_KEY_SIZE];
} ChiakiRPCrypt;

void chiaki_rpcrypt_aeropause_ps4_pre10(uint8_t *aeropause, const uint8_t *ambassador);
ChiakiErrorCode chiaki_rpcrypt_aeropause(ChiakiTarget target, size_t key_1_off, uint8_t *aeropause, const uint8_t *ambassador);
void chiaki_rpcrypt_init_regist_ps4_pre10(ChiakiRPCrypt *rpcrypt, const uint8_t *ambassador, uint32_t pin);
ChiakiErrorCode chiaki_rpcrypt_init_regist(ChiakiRPCrypt *rpcrypt, ChiakiTarget target, const uint8_t *ambassador, size_t key_0_off, uint32_t pin);
ChiakiErrorCode chiaki_rpcrypt_generate_iv(ChiakiRPCrypt *rpcrypt, uint8_t *iv, uint64_t counter);
ChiakiErrorCode chiaki_rpcrypt_encrypt(ChiakiRPCrypt *rpcrypt, uint64_t counter, const uint8_t *in, uint8_t *out, size_t sz);
ChiakiErrorCode chiaki_rpcrypt_decrypt(ChiakiRPCrypt *rpcrypt, uint64_t counter, const uint8_t *in, uint8_t *out, size_t sz);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_RPCRYPT_H
