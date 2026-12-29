/*
 * SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
 *
 * JNI wrapper for Chiaki-NG native library.
 * Exposes PSN holepunch registration and session management to Artemis RemotePlayInternetActivity.
 *
 * NOTE: This is currently a safe stub while the full chiaki-ng native library
 * (regist.c, holepunch.c, rudp.c, rpcrypt.c, session.c, nanopb) is wired into CMake.
 * All JNI entry points match RemotePlayInternetActivity signatures exactly and return
 * clean, informative results without crashing or leaking local references.
 */

#include <jni.h>
#include <android/log.h>
#include <string.h>
#include <stdlib.h>
#include <stdbool.h>
#include <pthread.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "ChiakiJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ChiakiJNI", __VA_ARGS__)

/* ------------------------------------------------------------------ */
/* Global state                                                       */
/* ------------------------------------------------------------------ */

static pthread_mutex_t g_state_lock = PTHREAD_MUTEX_INITIALIZER;
static char *g_psn_access_token = NULL;
static bool g_lib_initialized = false;

static void store_psn_token_locked(const char *token) {
    if (g_psn_access_token != NULL) {
        memset(g_psn_access_token, 0, strlen(g_psn_access_token));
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

/* ------------------------------------------------------------------ */
/* JNI: registerPsnHolepunch                                          */
/* ------------------------------------------------------------------ */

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

/* ------------------------------------------------------------------ */
/* JNI: establishSessionNative                                        */
/* ------------------------------------------------------------------ */

JNIEXPORT jboolean JNICALL
Java_com_limelight_RemotePlayInternetActivity_establishSessionNative(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    LOGI("establishSessionNative (stub): native Chiaki-NG session transport is not wired yet");
    return JNI_FALSE;
}

/* ------------------------------------------------------------------ */
/* JNI: stopSessionNative                                             */
/* ------------------------------------------------------------------ */

JNIEXPORT void JNICALL
Java_com_limelight_RemotePlayInternetActivity_stopSessionNative(JNIEnv *env, jobject obj) {
    (void)env;
    (void)obj;
    LOGI("stopSessionNative (stub)");
}

/* ------------------------------------------------------------------ */
/* JNI: setPsnAccessToken                                             */
/* ------------------------------------------------------------------ */

JNIEXPORT void JNICALL
Java_com_limelight_RemotePlayInternetActivity_setPsnAccessToken(JNIEnv *env, jobject obj, jstring token) {
    (void)obj;
    if (token == NULL) {
        pthread_mutex_lock(&g_state_lock);
        store_psn_token_locked(NULL);
        pthread_mutex_unlock(&g_state_lock);
        LOGI("Cleared cached PSN access token (native stub)");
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
    LOGI("PSN access token stored (native stub)");
}

/* ------------------------------------------------------------------ */
/* JNI: library lifecycle                                             */
/* ------------------------------------------------------------------ */

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    g_lib_initialized = true;
    LOGI("Chiaki JNI stub library loaded (initialized=%d)", g_lib_initialized ? 1 : 0);
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    pthread_mutex_lock(&g_state_lock);
    store_psn_token_locked(NULL);
    g_lib_initialized = false;
    pthread_mutex_unlock(&g_state_lock);
    LOGI("Chiaki JNI stub library unloaded");
}
