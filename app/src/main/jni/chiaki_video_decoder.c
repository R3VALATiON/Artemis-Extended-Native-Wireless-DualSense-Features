// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Android AMediaCodec hardware video decoder for PlayStation Remote Play (libchiaki).
// Fixes upstream non-recursive mutex deadlock when clearing the Surface.

#include "chiaki_video_decoder.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>

static int get_android_api_level(void)
{
	char prop[PROP_VALUE_MAX] = {0};
	if(__system_property_get("ro.build.version.sdk", prop) > 0)
		return atoi(prop);
	return 21;
}

typedef media_status_t (*AMediaCodec_setOutputSurface_fn)(AMediaCodec *, ANativeWindow *);

static media_status_t call_set_output_surface(AMediaCodec *codec, ANativeWindow *window)
{
	static AMediaCodec_setOutputSurface_fn fn = NULL;
	static bool resolved = false;
	if(!resolved)
	{
		fn = (AMediaCodec_setOutputSurface_fn)dlsym(RTLD_DEFAULT, "AMediaCodec_setOutputSurface");
		resolved = true;
	}
	if(!fn)
		return AMEDIA_ERROR_UNSUPPORTED;
	return fn(codec, window);
}

static void *output_thread_func(void *arg);

static const char *codec_mime(ChiakiCodec codec)
{
	switch(codec)
	{
		case CHIAKI_CODEC_H265:
		case CHIAKI_CODEC_H265_HDR:
			return "video/hevc";
		default:
			return "video/avc";
	}
}

static bool init_decoder_locked(ArtemisChiakiVideoDecoder *decoder)
{
	if(decoder->codec)
		return true;

	if(!decoder->window)
		return false;

	const char *mime = codec_mime(decoder->target_codec);
	decoder->codec = AMediaCodec_createDecoderByType(mime);
	if(!decoder->codec)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create AMediaCodec for %s", mime);
		return false;
	}

	AMediaFormat *format = AMediaFormat_new();
	AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width > 0 ? decoder->target_width : 1920);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height > 0 ? decoder->target_height : 1080);
	// Prefer low-latency decoding only on Android 11+ (API 30+) where KEY_LOW_LATENCY exists.
	bool tried_low_latency = false;
	if(get_android_api_level() >= 30)
	{
		AMediaFormat_setInt32(format, "low-latency", 1);
		tried_low_latency = true;
	}

	media_status_t status = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	if(status != AMEDIA_OK && tried_low_latency)
	{
		// Some vendor codecs reject KEY_LOW_LATENCY on API 30+; retry without it.
		CHIAKI_LOGW(decoder->log, "AMediaCodec configure with low-latency failed (%d); retrying standard format", (int)status);
		AMediaFormat_delete(format);
		format = AMediaFormat_new();
		AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width > 0 ? decoder->target_width : 1920);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height > 0 ? decoder->target_height : 1080);
		status = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
	}
	AMediaFormat_delete(format);
	if(status != AMEDIA_OK)
	{
		CHIAKI_LOGE(decoder->log, "Failed to configure AMediaCodec (%s): %d", mime, (int)status);
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
		return false;
	}

	status = AMediaCodec_start(decoder->codec);
	if(status != AMEDIA_OK)
	{
		CHIAKI_LOGE(decoder->log, "Failed to start AMediaCodec (%s): %d", mime, (int)status);
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
		return false;
	}

	decoder->shutdown_output = false;
	ChiakiErrorCode err = chiaki_thread_create(&decoder->output_thread, output_thread_func, decoder);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create video output thread");
		AMediaCodec_stop(decoder->codec);
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
		return false;
	}
	decoder->output_thread_started = true;
	CHIAKI_LOGI(decoder->log, "AMediaCodec started (%s %dx%d)", mime, decoder->target_width, decoder->target_height);
	return true;
}

static void kill_decoder_unlocked(ArtemisChiakiVideoDecoder *decoder)
{
	AMediaCodec *codec_to_free = NULL;
	bool join_thread = false;

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(decoder->codec)
	{
		decoder->shutdown_output = true;
		join_thread = decoder->output_thread_started;
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);

	if(join_thread)
	{
		chiaki_thread_join(&decoder->output_thread, NULL);
	}

	chiaki_mutex_lock(&decoder->codec_mutex);
	decoder->output_thread_started = false;
	codec_to_free = decoder->codec;
	decoder->codec = NULL;
	chiaki_mutex_unlock(&decoder->codec_mutex);

	if(codec_to_free)
	{
		AMediaCodec_stop(codec_to_free);
		AMediaCodec_delete(codec_to_free);
	}
}

ChiakiErrorCode artemis_chiaki_video_decoder_init(
	ArtemisChiakiVideoDecoder *decoder,
	ChiakiLog *log,
	int32_t target_width,
	int32_t target_height,
	ChiakiCodec codec)
{
	memset(decoder, 0, sizeof(*decoder));
	decoder->log = log;
	decoder->target_width = target_width;
	decoder->target_height = target_height;
	decoder->target_codec = codec;

	ChiakiErrorCode err = chiaki_mutex_init(&decoder->codec_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
		return err;

	return CHIAKI_ERR_SUCCESS;
}

void artemis_chiaki_video_decoder_fini(ArtemisChiakiVideoDecoder *decoder)
{
	kill_decoder_unlocked(decoder);

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);

	chiaki_mutex_fini(&decoder->codec_mutex);
}

void artemis_chiaki_video_decoder_set_surface(ArtemisChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface)
{
	ANativeWindow *new_window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;

	// If clearing or replacing an active surface, safely tear down decoder outside the lock first
	if(!new_window)
	{
		kill_decoder_unlocked(decoder);
		chiaki_mutex_lock(&decoder->codec_mutex);
		if(decoder->window)
		{
			ANativeWindow_release(decoder->window);
			decoder->window = NULL;
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	decoder->window = new_window;
	if(decoder->codec)
	{
		media_status_t st = call_set_output_surface(decoder->codec, decoder->window);
		if(st != AMEDIA_OK)
		{
			CHIAKI_LOGW(decoder->log, "AMediaCodec_setOutputSurface failed (%d), recreating decoder", (int)st);
			chiaki_mutex_unlock(&decoder->codec_mutex);
			kill_decoder_unlocked(decoder);
			chiaki_mutex_lock(&decoder->codec_mutex);
			init_decoder_locked(decoder);
		}
	}
	else
	{
		init_decoder_locked(decoder);
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

bool artemis_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user)
{
	(void)frames_lost;
	(void)frame_recovered;
	ArtemisChiakiVideoDecoder *decoder = (ArtemisChiakiVideoDecoder *)user;

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(!decoder->codec)
	{
		if(!init_decoder_locked(decoder))
		{
			chiaki_mutex_unlock(&decoder->codec_mutex);
			return true; // Drop cleanly until Surface is attached
		}
	}

	size_t offset = 0;
	while(offset < buf_size)
	{
		ssize_t buf_idx = AMediaCodec_dequeueInputBuffer(decoder->codec, 10000);
		if(buf_idx < 0)
		{
			CHIAKI_LOGW(decoder->log, "AMediaCodec_dequeueInputBuffer timeout/error: %zd", buf_idx);
			break;
		}
		size_t input_buf_size = 0;
		uint8_t *input_buf = AMediaCodec_getInputBuffer(decoder->codec, (size_t)buf_idx, &input_buf_size);
		if(!input_buf || input_buf_size == 0)
		{
			AMediaCodec_queueInputBuffer(decoder->codec, (size_t)buf_idx, 0, 0, decoder->timestamp_cur, 0);
			break;
		}
		size_t chunk = buf_size - offset;
		if(chunk > input_buf_size)
			chunk = input_buf_size;
		memcpy(input_buf, buf + offset, chunk);
		offset += chunk;

		media_status_t st = AMediaCodec_queueInputBuffer(
			decoder->codec, (size_t)buf_idx, 0, chunk, decoder->timestamp_cur, 0);
		decoder->timestamp_cur += 16667;
		if(st != AMEDIA_OK)
		{
			CHIAKI_LOGW(decoder->log, "AMediaCodec_queueInputBuffer failed: %d", (int)st);
			break;
		}
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);
	return true;
}

static void *output_thread_func(void *arg)
{
	ArtemisChiakiVideoDecoder *decoder = (ArtemisChiakiVideoDecoder *)arg;
	AMediaCodecBufferInfo info;

	while(true)
	{
		chiaki_mutex_lock(&decoder->codec_mutex);
		bool shutdown = decoder->shutdown_output;
		AMediaCodec *codec = decoder->codec;
		chiaki_mutex_unlock(&decoder->codec_mutex);

		if(shutdown || !codec)
			break;

		ssize_t status = AMediaCodec_dequeueOutputBuffer(codec, &info, 10000);
		if(status >= 0)
		{
			AMediaCodec_releaseOutputBuffer(codec, (size_t)status, info.size != 0);
		}
		else if(status == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED)
		{
			AMediaFormat *fmt = AMediaCodec_getOutputFormat(codec);
			if(fmt)
			{
				int32_t w = 0, h = 0;
				AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_WIDTH, &w);
				AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_HEIGHT, &h);
				CHIAKI_LOGI(decoder->log, "Video decoder output format changed: %dx%d", w, h);
				AMediaFormat_delete(fmt);
			}
		}
	}
	return NULL;
}
