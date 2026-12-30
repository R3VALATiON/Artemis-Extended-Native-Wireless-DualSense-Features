// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// JNI bridge exposing libchiaki (PSN holepunch + PIN-less auto-regist + live PS5/PS4 streaming)
// to Artemis Android.

#include <jni.h>
#include <android/log.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <ctype.h>
#include <unistd.h>

#include <chiaki/session.h>
#include <chiaki/opusdecoder.h>
#include <chiaki/remote/holepunch.h>
#include <chiaki/base64.h>
#include <chiaki/discovery.h>
#include <chiaki/log.h>
#include <chiaki/controller.h>
#include <chiaki/regist.h>

#include "chiaki_video_decoder.h"
#include "chiaki_audio_output.h"

#define LOG_TAG "ArtemisChiaki"
#define JNI_FN(name) Java_com_limelight_remoteplay_ChiakiNative_##name

static JavaVM *g_jvm = NULL;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
	(void)reserved;
	g_jvm = vm;
	return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved)
{
	(void)vm;
	(void)reserved;
	g_jvm = NULL;
}

static JNIEnv *attach_env(bool *did_attach)
{
	*did_attach = false;
	if(!g_jvm)
		return NULL;
	JNIEnv *env = NULL;
	if((*g_jvm)->GetEnv(g_jvm, (void **)&env, JNI_VERSION_1_6) == JNI_OK)
		return env;
	if((*g_jvm)->AttachCurrentThread(g_jvm, &env, NULL) == JNI_OK)
	{
		*did_attach = true;
		return env;
	}
	return NULL;
}

static void detach_env(bool did_attach)
{
	if(did_attach && g_jvm)
		(*g_jvm)->DetachCurrentThread(g_jvm);
}

static void android_log_cb(ChiakiLogLevel level, const char *msg, void *user)
{
	(void)user;
	int prio = ANDROID_LOG_INFO;
	switch(level)
	{
		case CHIAKI_LOG_DEBUG: prio = ANDROID_LOG_DEBUG; break;
		case CHIAKI_LOG_VERBOSE: prio = ANDROID_LOG_VERBOSE; break;
		case CHIAKI_LOG_INFO: prio = ANDROID_LOG_INFO; break;
		case CHIAKI_LOG_WARNING: prio = ANDROID_LOG_WARN; break;
		case CHIAKI_LOG_ERROR: prio = ANDROID_LOG_ERROR; break;
		default: prio = ANDROID_LOG_INFO; break;
	}
	__android_log_print(prio, LOG_TAG, "%s", msg ? msg : "");
}

static int hex_val(char c)
{
	if(c >= '0' && c <= '9') return c - '0';
	if(c >= 'a' && c <= 'f') return 10 + (c - 'a');
	if(c >= 'A' && c <= 'F') return 10 + (c - 'A');
	return -1;
}

static bool parse_hex_bytes(const char *hex, uint8_t *out, size_t *out_len)
{
	if(!hex || !out || !out_len)
		return false;
	size_t hex_len = strlen(hex);
	if(hex_len == 0 || (hex_len % 2) != 0)
		return false;
	size_t bytes = hex_len / 2;
	if(bytes > *out_len)
		return false;
	for(size_t i = 0; i < bytes; i++)
	{
		int hi = hex_val(hex[i * 2]);
		int lo = hex_val(hex[i * 2 + 1]);
		if(hi < 0 || lo < 0)
			return false;
		out[i] = (uint8_t)((hi << 4) | lo);
	}
	*out_len = bytes;
	return true;
}

typedef struct artemis_chiaki_session_ctx_t
{
	ChiakiLog log;
	ChiakiSession session;
	bool session_initialized;
	ChiakiHolepunchSession holepunch;
	ChiakiOpusDecoder opus_decoder;
	bool opus_initialized;
	ArtemisChiakiVideoDecoder video_decoder;
	bool video_initialized;
	void *audio_output;
	atomic_bool connected;

	jobject callback_obj; // GlobalRef to ChiakiNative.SessionCallback
	jmethodID mid_on_session_event;
	jmethodID mid_on_rumble;
	jmethodID mid_on_psn_registered;
	jmethodID mid_on_native_log;
} ArtemisChiakiSessionCtx;

#define ARTEMIS_EVENT_CONNECTED 1
#define ARTEMIS_EVENT_LOGIN_PIN_REQUEST 2
#define ARTEMIS_EVENT_QUIT 3

static void call_on_native_log(ArtemisChiakiSessionCtx *ctx, int level, const char *msg)
{
	if(!ctx || !ctx->callback_obj || !ctx->mid_on_native_log)
		return;
	bool attached = false;
	JNIEnv *env = attach_env(&attached);
	if(!env) return;
	jstring jmsg = (*env)->NewStringUTF(env, msg ? msg : "");
	(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_native_log, (jint)level, jmsg);
	(*env)->DeleteLocalRef(env, jmsg);
	if((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	detach_env(attached);
}

static void call_on_status(ArtemisChiakiSessionCtx *ctx, const char *msg)
{
	__android_log_print(ANDROID_LOG_INFO, LOG_TAG, "%s", msg ? msg : "");
	call_on_native_log(ctx, (int)CHIAKI_LOG_INFO, msg);
}

static void android_log_ctx_cb(ChiakiLogLevel level, const char *msg, void *user)
{
	android_log_cb(level, msg, user);
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)user;
	if(!ctx || !msg)
		return;
	// Once streaming is live, only forward ERROR logs over JNI so INFO/WARN messages
	// never stall real-time video/audio threads with AttachCurrentThread/NewStringUTF.
	bool is_connected = atomic_load_explicit(&ctx->connected, memory_order_acquire);
	if(level == CHIAKI_LOG_ERROR
		|| (!is_connected && (level == CHIAKI_LOG_INFO || level == CHIAKI_LOG_WARNING)))
	{
		call_on_native_log(ctx, (int)level, msg);
	}
}

static void session_event_cb(ChiakiEvent *event, void *user)
{
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)user;
	if(!ctx || !event || !ctx->callback_obj)
		return;

	bool attached = false;
	JNIEnv *env = attach_env(&attached);
	if(!env)
		return;

	switch(event->type)
	{
		case CHIAKI_EVENT_CONNECTED:
			atomic_store_explicit(&ctx->connected, true, memory_order_release);
			if(ctx->mid_on_session_event)
				(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_session_event,
					(jint)ARTEMIS_EVENT_CONNECTED, (jint)0, NULL);
			break;

		case CHIAKI_EVENT_HOLEPUNCH:
			call_on_status(ctx,
				event->data_holepunch.finished
					? "holepunch NAT traversal ready — opening media stream…"
					: "holepunch Opening peer-to-peer data channel…");
			break;

		case CHIAKI_EVENT_REGIST:
			if(ctx->mid_on_psn_registered)
			{
				ChiakiRegisteredHost *h = &event->host;
				char mac_str[18];
				snprintf(mac_str, sizeof(mac_str), "%02x:%02x:%02x:%02x:%02x:%02x",
					h->server_mac[0], h->server_mac[1], h->server_mac[2],
					h->server_mac[3], h->server_mac[4], h->server_mac[5]);

				char rk_buf[CHIAKI_SESSION_AUTH_SIZE + 1];
				memset(rk_buf, 0, sizeof(rk_buf));
				memcpy(rk_buf, h->rp_regist_key, CHIAKI_SESSION_AUTH_SIZE);

				char morning_b64[64] = {0};
				chiaki_base64_encode(h->rp_key, sizeof(h->rp_key), morning_b64, sizeof(morning_b64));

				jstring jnickname = (*env)->NewStringUTF(env, h->server_nickname);
				jstring jmac = (*env)->NewStringUTF(env, mac_str);
				jstring jrk = (*env)->NewStringUTF(env, rk_buf);
				jstring jmorning = (*env)->NewStringUTF(env, morning_b64);
				(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_psn_registered,
					jnickname, jmac, jrk, jmorning, (jint)h->rp_key_type, (jint)h->target);
				(*env)->DeleteLocalRef(env, jnickname);
				(*env)->DeleteLocalRef(env, jmac);
				(*env)->DeleteLocalRef(env, jrk);
				(*env)->DeleteLocalRef(env, jmorning);
			}
			break;

		case CHIAKI_EVENT_RUMBLE:
			if(ctx->mid_on_rumble)
				(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_rumble,
					(jint)event->rumble.left, (jint)event->rumble.right);
			break;

		case CHIAKI_EVENT_LOGIN_PIN_REQUEST:
			if(ctx->mid_on_session_event)
				(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_session_event,
					(jint)ARTEMIS_EVENT_LOGIN_PIN_REQUEST,
					(jint)(event->login_pin_request.pin_incorrect ? 1 : 0),
					NULL);
			break;

		case CHIAKI_EVENT_QUIT:
			if(ctx->mid_on_session_event)
			{
				const char *reason_str = event->quit.reason_str
					? event->quit.reason_str
					: chiaki_quit_reason_string(event->quit.reason);
				jstring jreason = (*env)->NewStringUTF(env, reason_str ? reason_str : "");
				(*env)->CallVoidMethod(env, ctx->callback_obj, ctx->mid_on_session_event,
					(jint)ARTEMIS_EVENT_QUIT, (jint)event->quit.reason, jreason);
				(*env)->DeleteLocalRef(env, jreason);
			}
			break;

		default:
			break;
	}

	if((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	detach_env(attached);
}

JNIEXPORT void JNICALL JNI_FN(nativeSetCaBundlePath)(JNIEnv *env, jclass cls, jstring jpath)
{
	(void)cls;
	if(!jpath) return;
	const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
	if(path && path[0] != '\0')
	{
		setenv("SSL_CERT_FILE", path, 1);
		setenv("CURL_CA_BUNDLE", path, 1);
		if(access("/apex/com.android.conscrypt/cacerts", R_OK) == 0)
			setenv("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts", 1);
		else
			setenv("SSL_CERT_DIR", "/system/etc/security/cacerts", 1);
		__android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Configured SSL_CERT_FILE=%s", path);
	}
	if(path) (*env)->ReleaseStringUTFChars(env, jpath, path);
}

JNIEXPORT jstring JNICALL JNI_FN(nativeGenerateClientDuid)(JNIEnv *env, jclass cls)
{
	(void)cls;
	char buf[CHIAKI_DUID_STR_SIZE] = {0};
	size_t len = sizeof(buf);
	ChiakiErrorCode err = chiaki_holepunch_generate_client_device_uid(buf, &len);
	if(err != CHIAKI_ERR_SUCCESS)
		return NULL;
	return (*env)->NewStringUTF(env, buf);
}

static bool resolve_callback_methods(JNIEnv *env, ArtemisChiakiSessionCtx *ctx, jobject callback)
{
	if(!callback)
		return false;
	ctx->callback_obj = (*env)->NewGlobalRef(env, callback);
	jclass cb_cls = (*env)->GetObjectClass(env, callback);
	ctx->mid_on_session_event = (*env)->GetMethodID(env, cb_cls, "onSessionEvent", "(IILjava/lang/String;)V");
	ctx->mid_on_rumble = (*env)->GetMethodID(env, cb_cls, "onRumble", "(II)V");
	ctx->mid_on_psn_registered = (*env)->GetMethodID(env, cb_cls, "onPsnRegistered",
		"(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;II)V");
	ctx->mid_on_native_log = (*env)->GetMethodID(env, cb_cls, "onNativeLog", "(ILjava/lang/String;)V");
	(*env)->DeleteLocalRef(env, cb_cls);
	if((*env)->ExceptionCheck(env))
	{
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
		return false;
	}
	return true;
}

static void free_session_ctx(JNIEnv *env, ArtemisChiakiSessionCtx *ctx)
{
	if(!ctx) return;
	bool session_owned_holepunch = ctx->session_initialized && ctx->session.holepunch_session != NULL;
	if(ctx->session_initialized)
	{
		chiaki_session_fini(&ctx->session);
		ctx->session_initialized = false;
		if(session_owned_holepunch)
		{
			// chiaki_session_fini already freed session->holepunch_session; avoid double-fini crash
			ctx->holepunch = NULL;
		}
	}
	if(ctx->holepunch)
	{
		chiaki_holepunch_session_fini(ctx->holepunch);
		ctx->holepunch = NULL;
	}
	if(ctx->video_initialized)
	{
		artemis_chiaki_video_decoder_fini(&ctx->video_decoder);
		ctx->video_initialized = false;
	}
	if(ctx->opus_initialized)
	{
		chiaki_opus_decoder_fini(&ctx->opus_decoder);
		ctx->opus_initialized = false;
	}
	if(ctx->audio_output)
	{
		artemis_chiaki_audio_output_free(ctx->audio_output);
		ctx->audio_output = NULL;
	}
	if(ctx->callback_obj && env)
	{
		(*env)->DeleteGlobalRef(env, ctx->callback_obj);
		ctx->callback_obj = NULL;
	}
	free(ctx);
}

JNIEXPORT jlong JNICALL JNI_FN(nativeCreateAndStartSession)(
	JNIEnv *env,
	jclass cls,
	jstring jhost,
	jboolean jps5,
	jstring jregist_key,
	jstring jmorning_b64,
	jint jwidth,
	jint jheight,
	jint jfps,
	jint jbitrate,
	jint jcodec,
	jboolean juse_psn,
	jboolean jauto_regist_only,
	jstring jpsn_access_token,
	jstring jclient_duid_hex,
	jstring jduid_hex,
	jstring jpsn_account_id_b64,
	jobject jcallback)
{
	(void)cls;
	(void)jclient_duid_hex;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)calloc(1, sizeof(ArtemisChiakiSessionCtx));
	if(!ctx)
		return 0;

	atomic_init(&ctx->connected, false);
	chiaki_log_init(&ctx->log,
		CHIAKI_LOG_INFO | CHIAKI_LOG_WARNING | CHIAKI_LOG_ERROR, android_log_ctx_cb, ctx);
	if(!resolve_callback_methods(env, ctx, jcallback))
	{
		free_session_ctx(env, ctx);
		return 0;
	}

	const char *host = jhost ? (*env)->GetStringUTFChars(env, jhost, NULL) : NULL;
	const char *duid_hex = jduid_hex ? (*env)->GetStringUTFChars(env, jduid_hex, NULL) : NULL;
	const char *psn_token = jpsn_access_token ? (*env)->GetStringUTFChars(env, jpsn_access_token, NULL) : NULL;
	const char *account_id_b64 = jpsn_account_id_b64 ? (*env)->GetStringUTFChars(env, jpsn_account_id_b64, NULL) : NULL;
	const char *regist_key = jregist_key ? (*env)->GetStringUTFChars(env, jregist_key, NULL) : NULL;
	const char *morning_b64 = jmorning_b64 ? (*env)->GetStringUTFChars(env, jmorning_b64, NULL) : NULL;

	ChiakiConnectInfo ci;
	memset(&ci, 0, sizeof(ci));
	ci.ps5 = (bool)jps5;
	ci.host = (host && host[0] != '\0') ? host : "0.0.0.0";
	ci.video_profile.width = (unsigned int)(jwidth > 0 ? jwidth : 1920);
	ci.video_profile.height = (unsigned int)(jheight > 0 ? jheight : 1080);
	ci.video_profile.max_fps = (unsigned int)(jfps > 0 ? jfps : 60);
	ci.video_profile.bitrate = (unsigned int)(jbitrate > 0 ? jbitrate : 15000);
	ci.video_profile.codec = (ChiakiCodec)jcodec;
	ci.video_profile_auto_downgrade = true;
	ci.enable_keyboard = false;
	ci.enable_dualsense = (bool)jps5;
	ci.auto_regist = (bool)jauto_regist_only;
	ci.packet_loss_max = 1.0;
	ci.enable_idr_on_fec_failure = true;

	bool ok = true;

	if(juse_psn)
	{
		if(!psn_token || psn_token[0] == '\0' || !duid_hex || duid_hex[0] == '\0' || !account_id_b64 || account_id_b64[0] == '\0')
		{
			call_on_status(ctx, "Missing PSN token, Account ID, or console DUID.");
			ok = false;
		}
		else
		{
			size_t acct_len = sizeof(ci.psn_account_id);
			if(chiaki_base64_decode(account_id_b64, strlen(account_id_b64), ci.psn_account_id, &acct_len) != CHIAKI_ERR_SUCCESS
				|| acct_len != CHIAKI_PSN_ACCOUNT_ID_SIZE)
			{
				call_on_status(ctx, "Invalid PSN Account ID (expected 8-byte base64).");
				ok = false;
			}
		}

		uint8_t duid_bytes[64];
		size_t duid_bytes_len = sizeof(duid_bytes);
		if(ok && !parse_hex_bytes(duid_hex, duid_bytes, &duid_bytes_len))
		{
			call_on_status(ctx, "Invalid console DUID hex format.");
			ok = false;
		}

		if(ok)
		{
			call_on_status(ctx, "Connecting to PlayStation Network…");
			ctx->holepunch = chiaki_holepunch_session_init(psn_token, &ctx->log);
			if(!ctx->holepunch)
			{
				call_on_status(ctx, "Failed to initialize PSN holepunch session.");
				ok = false;
			}
		}

		if(ok)
		{
			chiaki_holepunch_upnp_discover(ctx->holepunch);
			call_on_status(ctx, "Creating PSN Remote Play session…");
			ChiakiErrorCode err = chiaki_holepunch_session_create(ctx->holepunch);
			if(err != CHIAKI_ERR_SUCCESS)
			{
				char buf[160];
				snprintf(buf, sizeof(buf), "PSN session create failed: %s", chiaki_error_string(err));
				call_on_status(ctx, buf);
				ok = false;
			}
		}

		if(ok)
		{
			ChiakiErrorCode err = holepunch_session_create_offer(ctx->holepunch);
			if(err != CHIAKI_ERR_SUCCESS)
			{
				char buf[160];
				snprintf(buf, sizeof(buf), "Failed to create NAT offer: %s", chiaki_error_string(err));
				call_on_status(ctx, buf);
				ok = false;
			}
		}

		if(ok)
		{
			call_on_status(ctx, "Waking console through PSN…");
			ChiakiHolepunchConsoleType ctype = jps5
				? CHIAKI_HOLEPUNCH_CONSOLE_TYPE_PS5
				: CHIAKI_HOLEPUNCH_CONSOLE_TYPE_PS4;
			ChiakiErrorCode err = chiaki_holepunch_session_start(ctx->holepunch, duid_bytes, ctype);
			if(err != CHIAKI_ERR_SUCCESS)
			{
				char buf[160];
				snprintf(buf, sizeof(buf), "PSN wake/start failed: %s", chiaki_error_string(err));
				call_on_status(ctx, buf);
				ok = false;
			}
		}

		if(ok)
		{
			call_on_status(ctx, "Punching UDP control channel to console…");
			ChiakiErrorCode err = chiaki_holepunch_session_punch_hole(ctx->holepunch, CHIAKI_HOLEPUNCH_PORT_TYPE_CTRL);
			if(err != CHIAKI_ERR_SUCCESS)
			{
				char buf[160];
				snprintf(buf, sizeof(buf), "Control NAT traversal failed: %s", chiaki_error_string(err));
				call_on_status(ctx, buf);
				ok = false;
			}
		}

		if(ok)
		{
			ci.holepunch_session = ctx->holepunch;
			call_on_status(ctx, jauto_regist_only
				? "Auto-registering with console over PSN (no PIN needed)…"
				: "Auto-registering & starting Remote Play stream…");
		}
	}
	else
	{
		if(!host || host[0] == '\0' || !regist_key || !morning_b64)
		{
			call_on_status(ctx, "Missing Local IP or stored console registration keys.");
			ok = false;
		}
		else
		{
			memset(ci.regist_key, 0, sizeof(ci.regist_key));
			size_t rlen = strlen(regist_key);
			if(rlen > sizeof(ci.regist_key)) rlen = sizeof(ci.regist_key);
			memcpy(ci.regist_key, regist_key, rlen);

			size_t mlen = sizeof(ci.morning);
			if(chiaki_base64_decode(morning_b64, strlen(morning_b64), ci.morning, &mlen) != CHIAKI_ERR_SUCCESS
				|| mlen != sizeof(ci.morning))
			{
				call_on_status(ctx, "Stored console RP-Key (morning) is invalid.");
				ok = false;
			}
		}
	}

	if(ok && !jauto_regist_only)
	{
		if(artemis_chiaki_video_decoder_init(&ctx->video_decoder, &ctx->log,
				(int32_t)ci.video_profile.width, (int32_t)ci.video_profile.height,
				(int32_t)ci.video_profile.max_fps,
				ci.video_profile.codec) != CHIAKI_ERR_SUCCESS)
		{
			call_on_status(ctx, "Failed to initialize hardware video decoder.");
			ok = false;
		}
		else
		{
			ctx->video_initialized = true;
		}

		if(ok)
		{
			ctx->audio_output = artemis_chiaki_audio_output_new(&ctx->log);
			if(!ctx->audio_output)
			{
				call_on_status(ctx, "Failed to allocate audio output.");
				ok = false;
			}
			else
			{
				chiaki_opus_decoder_init(&ctx->opus_decoder, &ctx->log);
				ctx->opus_initialized = true;
				chiaki_opus_decoder_set_cb(&ctx->opus_decoder,
					artemis_chiaki_audio_output_settings,
					artemis_chiaki_audio_output_frame,
					ctx->audio_output);
			}
		}
	}

	if(ok)
	{
		ChiakiErrorCode err = chiaki_session_init(&ctx->session, &ci, &ctx->log);
		if(err != CHIAKI_ERR_SUCCESS)
		{
			char buf[160];
			snprintf(buf, sizeof(buf), "chiaki_session_init failed: %s", chiaki_error_string(err));
			call_on_status(ctx, buf);
			ok = false;
		}
		else
		{
			ctx->session_initialized = true;
			chiaki_session_set_event_cb(&ctx->session, session_event_cb, ctx);
			if(!jauto_regist_only)
			{
				chiaki_session_set_video_sample_cb(&ctx->session,
					artemis_chiaki_video_decoder_video_sample, &ctx->video_decoder);
				ChiakiAudioSink audio_sink;
				chiaki_opus_decoder_get_sink(&ctx->opus_decoder, &audio_sink);
				chiaki_session_set_audio_sink(&ctx->session, &audio_sink);
			}

			err = chiaki_session_start(&ctx->session);
			if(err != CHIAKI_ERR_SUCCESS)
			{
				char buf[160];
				snprintf(buf, sizeof(buf), "chiaki_session_start failed: %s", chiaki_error_string(err));
				call_on_status(ctx, buf);
				ok = false;
			}
		}
	}

	if(host) (*env)->ReleaseStringUTFChars(env, jhost, host);
	if(duid_hex) (*env)->ReleaseStringUTFChars(env, jduid_hex, duid_hex);
	if(psn_token) (*env)->ReleaseStringUTFChars(env, jpsn_access_token, psn_token);
	if(account_id_b64) (*env)->ReleaseStringUTFChars(env, jpsn_account_id_b64, account_id_b64);
	if(regist_key) (*env)->ReleaseStringUTFChars(env, jregist_key, regist_key);
	if(morning_b64) (*env)->ReleaseStringUTFChars(env, jmorning_b64, morning_b64);

	if(!ok)
	{
		free_session_ctx(env, ctx);
		return 0;
	}
	return (jlong)(intptr_t)ctx;
}

JNIEXPORT void JNICALL JNI_FN(nativeSetSurface)(JNIEnv *env, jclass cls, jlong handle, jobject surface)
{
	(void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->video_initialized) return;
	artemis_chiaki_video_decoder_set_surface(&ctx->video_decoder, env, surface);
}

JNIEXPORT void JNICALL JNI_FN(nativeSetControllerState)(
	JNIEnv *env, jclass cls, jlong handle,
	jint buttons, jint l2, jint r2,
	jint lx, jint ly, jint rx, jint ry)
{
	(void)env;
	(void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->session_initialized) return;

	ChiakiControllerState state;
	chiaki_controller_state_set_idle(&state);
	state.buttons = (uint32_t)buttons;
	state.l2_state = (uint8_t)(l2 < 0 ? 0 : (l2 > 255 ? 255 : l2));
	state.r2_state = (uint8_t)(r2 < 0 ? 0 : (r2 > 255 ? 255 : r2));
	state.left_x = (int16_t)lx;
	state.left_y = (int16_t)ly;
	state.right_x = (int16_t)rx;
	state.right_y = (int16_t)ry;
	chiaki_session_set_controller_state(&ctx->session, &state);
}

JNIEXPORT void JNICALL JNI_FN(nativeSetLoginPin)(JNIEnv *env, jclass cls, jlong handle, jstring jpin)
{
	(void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->session_initialized || !jpin) return;
	const char *pin = (*env)->GetStringUTFChars(env, jpin, NULL);
	if(pin)
	{
		chiaki_session_set_login_pin(&ctx->session, (const uint8_t *)pin, strlen(pin));
		(*env)->ReleaseStringUTFChars(env, jpin, pin);
	}
}

JNIEXPORT void JNICALL JNI_FN(nativeGoHome)(JNIEnv *env, jclass cls, jlong handle)
{
	(void)env; (void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->session_initialized) return;
	chiaki_session_go_home(&ctx->session);
}

JNIEXPORT void JNICALL JNI_FN(nativeGotoBed)(JNIEnv *env, jclass cls, jlong handle)
{
	(void)env; (void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->session_initialized) return;
	chiaki_session_goto_bed(&ctx->session);
}

JNIEXPORT void JNICALL JNI_FN(nativeRequestIdr)(JNIEnv *env, jclass cls, jlong handle)
{
	(void)env; (void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx || !ctx->session_initialized) return;
	chiaki_session_request_idr(&ctx->session);
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeWakeupLocal)(
	JNIEnv *env, jclass cls, jstring jhost, jstring jregist_key_hex, jboolean jps5)
{
	(void)cls;
	if(!jhost || !jregist_key_hex) return JNI_FALSE;
	const char *host = (*env)->GetStringUTFChars(env, jhost, NULL);
	const char *reg = (*env)->GetStringUTFChars(env, jregist_key_hex, NULL);
	if(!host || !reg)
	{
		if(host) (*env)->ReleaseStringUTFChars(env, jhost, host);
		if(reg) (*env)->ReleaseStringUTFChars(env, jregist_key_hex, reg);
		return JNI_FALSE;
	}

	uint64_t credential = (uint64_t)strtoull(reg, NULL, 16);
	ChiakiLog log;
	chiaki_log_init(&log, CHIAKI_LOG_INFO | CHIAKI_LOG_WARNING | CHIAKI_LOG_ERROR, NULL, NULL);
	ChiakiErrorCode err = chiaki_discovery_wakeup(&log, NULL, host, credential, jps5 == JNI_TRUE);
	__android_log_print(ANDROID_LOG_INFO, "ArtemisChiaki",
		"nativeWakeupLocal host=%s ps5=%d err=%s", host, (int)jps5, chiaki_error_string(err));

	(*env)->ReleaseStringUTFChars(env, jhost, host);
	(*env)->ReleaseStringUTFChars(env, jregist_key_hex, reg);
	return err == CHIAKI_ERR_SUCCESS ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nativeStopAndDestroySession)(JNIEnv *env, jclass cls, jlong handle)
{
	(void)cls;
	ArtemisChiakiSessionCtx *ctx = (ArtemisChiakiSessionCtx *)(intptr_t)handle;
	if(!ctx) return;

	if(ctx->holepunch)
	{
		chiaki_holepunch_main_thread_cancel(ctx->holepunch, true);
	}
	if(ctx->session_initialized)
	{
		chiaki_session_stop(&ctx->session);
		chiaki_session_join(&ctx->session);
	}
	free_session_ctx(env, ctx);
}
