// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Low-latency Android AMediaCodec hardware video decoder for PlayStation Remote Play (libchiaki).
// Applies vendor-specific low-latency decoder hints with tiered fallback, boosts output thread
// priority, drains stale frames so only the newest frame renders, and returns false on drops
// so libchiaki immediately requests IDR recovery.

#include "chiaki_video_decoder.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <android/native_window_jni.h>
#include <ctype.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/system_properties.h>
#include <time.h>

static int get_android_api_level(void)
{
	static int cached_api = 0;
	if(cached_api > 0)
		return cached_api;
	char prop[PROP_VALUE_MAX] = {0};
	if(__system_property_get("ro.build.version.sdk", prop) > 0)
	{
		cached_api = atoi(prop);
		if(cached_api > 0)
			return cached_api;
	}
	return 21;
}

static int64_t monotonic_time_ns(void)
{
	struct timespec ts;
	if(clock_gettime(CLOCK_MONOTONIC, &ts) == 0)
		return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
	return 0;
}

typedef media_status_t (*AMediaCodec_setOutputSurface_fn)(AMediaCodec *, ANativeWindow *);
typedef media_status_t (*AMediaCodec_getName_fn)(AMediaCodec *, char **);
typedef void (*AMediaCodec_releaseName_fn)(AMediaCodec *, char *);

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

static void get_codec_name_lower(AMediaCodec *codec, char *out, size_t out_size)
{
	out[0] = '\0';
	static AMediaCodec_getName_fn get_name_fn = NULL;
	static AMediaCodec_releaseName_fn rel_name_fn = NULL;
	static bool resolved = false;
	if(!resolved)
	{
		get_name_fn = (AMediaCodec_getName_fn)dlsym(RTLD_DEFAULT, "AMediaCodec_getName");
		rel_name_fn = (AMediaCodec_releaseName_fn)dlsym(RTLD_DEFAULT, "AMediaCodec_releaseName");
		resolved = true;
	}
	if(!get_name_fn || !rel_name_fn)
		return;
	char *raw = NULL;
	if(get_name_fn(codec, &raw) == AMEDIA_OK && raw)
	{
		size_t i = 0;
		for(; raw[i] != '\0' && i + 1 < out_size; ++i)
			out[i] = (char)tolower((unsigned char)raw[i]);
		out[i] = '\0';
		rel_name_fn(codec, raw);
	}
}

static bool starts_with(const char *str, const char *prefix)
{
	return strncmp(str, prefix, strlen(prefix)) == 0;
}

static bool is_qcom_decoder(const char *name)
{
	return starts_with(name, "omx.qcom.") || starts_with(name, "c2.qti.") || starts_with(name, "c2.qcom.");
}

static bool is_mtk_decoder(const char *name)
{
	return starts_with(name, "omx.mtk.") || starts_with(name, "c2.mtk.");
}

static bool is_exynos_decoder(const char *name)
{
	return starts_with(name, "omx.exynos.") || starts_with(name, "c2.exynos.");
}

static bool is_hisi_decoder(const char *name)
{
	return starts_with(name, "omx.hisi.") || starts_with(name, "c2.hisi.");
}

static bool is_nvidia_decoder(const char *name)
{
	return starts_with(name, "omx.nvidia.") || starts_with(name, "c2.nvidia.");
}

static void *output_thread_func(void *arg);
static bool queue_access_unit_locked(ArtemisChiakiVideoDecoder *decoder, const uint8_t *buf, size_t buf_size, bool advance_pts);

// True when every NAL unit in this Annex-B buffer is a parameter set (HEVC
// VPS/SPS/PPS or H.264 SPS/PPS). libchiaki uses this layout for the profile
// header passed to video_sample right after a profile switch.
static bool is_parameter_set_buffer(ArtemisChiakiVideoDecoder *decoder, const uint8_t *buf, size_t size)
{
	bool any = false;
	bool hevc = decoder->target_codec == CHIAKI_CODEC_H265 || decoder->target_codec == CHIAKI_CODEC_H265_HDR;
	size_t i = 0;
	while(i + 3 < size)
	{
		if(buf[i] == 0 && buf[i + 1] == 0 && buf[i + 2] == 1)
		{
			i += 3;
			if(i >= size)
				break;
			int type = hevc ? ((buf[i] >> 1) & 0x3F) : (buf[i] & 0x1F);
			bool is_param = hevc ? (type == 32 || type == 33 || type == 34) : (type == 7 || type == 8);
			if(!is_param)
				return false;
			any = true;
		}
		else
			i++;
	}
	return any;
}

static void remember_parameter_sets_locked(ArtemisChiakiVideoDecoder *decoder, const uint8_t *buf, size_t size)
{
	if(decoder->param_sets && decoder->param_sets_size == size && memcmp(decoder->param_sets, buf, size) == 0)
		return;
	uint8_t *copy = malloc(size);
	if(!copy)
		return;
	memcpy(copy, buf, size);
	free(decoder->param_sets);
	decoder->param_sets = copy;
	decoder->param_sets_size = size;
}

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

static AMediaFormat *build_format_for_tier(
	ArtemisChiakiVideoDecoder *decoder,
	const char *mime,
	const char *codec_name,
	int api,
	int tier)
{
	AMediaFormat *format = AMediaFormat_new();
	AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, decoder->target_width > 0 ? decoder->target_width : 1920);
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, decoder->target_height > 0 ? decoder->target_height : 1080);

	if(tier >= 3)
	{
		// Tier 3: bare minimum baseline format for maximum compatibility
		return format;
	}

	int32_t fps = decoder->target_fps > 0 ? decoder->target_fps : 60;
	AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_FRAME_RATE, fps);

	if(api >= 30)
		AMediaFormat_setInt32(format, "low-latency", 1);

	if(api >= 23)
		AMediaFormat_setInt32(format, "priority", 0);

	if(tier >= 2)
	{
		// Tier 2: standard Android low-latency + realtime priority only
		return format;
	}

	// Tier 0 & Tier 1: apply vendor-specific low-latency decoder extensions
	if(api >= 26)
	{
		if(is_qcom_decoder(codec_name))
		{
			bool is_omx = starts_with(codec_name, "omx.qcom.");
			AMediaFormat_setInt32(format, "vendor.qti-ext-dec-low-latency.enable", 1);
			AMediaFormat_setInt32(format, "vendor.qti-ext-dec-picture-order.enable", is_omx ? 0 : 1);
			if(tier == 0)
			{
				// Snapdragon 8 Gen 2/3/Elite output SW fencing hints
				AMediaFormat_setInt32(format, "vendor.qti-ext-output-sw-fence-enable.value", 1);
				AMediaFormat_setInt32(format, "vendor.qti-ext-output-fence.enable", 1);
				AMediaFormat_setInt32(format, "vendor.qti-ext-output-fence.fence_type", 1);
			}
		}
		else if(is_mtk_decoder(codec_name))
		{
			AMediaFormat_setInt32(format, "vdec-lowlatency", 1);
			AMediaFormat_setInt32(format, "vendor.mtk.vdec.low-latency.mode", 1);
			AMediaFormat_setInt32(format, "vendor.mtk.vdec.disable-idle", 1);
		}
		else if(is_exynos_decoder(codec_name))
		{
			AMediaFormat_setInt32(format, "vendor.rtc-ext-dec-low-latency.enable", 1);
		}
		else if(is_hisi_decoder(codec_name))
		{
			AMediaFormat_setInt32(format, "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1);
			AMediaFormat_setInt32(format, "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1);
		}
		else if(is_nvidia_decoder(codec_name))
		{
			AMediaFormat_setInt32(format, "media.low-latency.enable", 1);
			AMediaFormat_setInt32(format, "vendor.low-latency.enable", 1);
			AMediaFormat_setInt32(format, "disable-output-reorder", 1);
		}
	}

	if(tier == 0 && api >= 23)
	{
		// Tier 0: request maximum decoder clock rate & zero B-frame reordering
		AMediaFormat_setInt32(format, "operating-rate", 32767);
		AMediaFormat_setInt32(format, "max-bframes", 0);
	}

	return format;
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

	char codec_name[128];
	get_codec_name_lower(decoder->codec, codec_name, sizeof(codec_name));
	int api = get_android_api_level();

	media_status_t status = AMEDIA_ERROR_UNKNOWN;
	int configured_tier = -1;
	for(int tier = 0; tier <= 3; ++tier)
	{
		AMediaFormat *format = build_format_for_tier(decoder, mime, codec_name, api, tier);
		status = AMediaCodec_configure(decoder->codec, format, decoder->window, NULL, 0);
		AMediaFormat_delete(format);
		if(status == AMEDIA_OK)
		{
			configured_tier = tier;
			break;
		}
		CHIAKI_LOGW(decoder->log, "AMediaCodec configure tier %d failed (%d) for %s; trying fallback",
			tier, (int)status, codec_name[0] ? codec_name : mime);
	}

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

	atomic_store_explicit(&decoder->shutdown_output, false, memory_order_release);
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
	decoder->log_next_sample = true;
	CHIAKI_LOGI(decoder->log, "AMediaCodec started (%s [%s] %dx%d@%dfps, ll-tier=%d)",
		mime, codec_name[0] ? codec_name : "default",
		decoder->target_width, decoder->target_height, decoder->target_fps, configured_tier);
	return true;
}

// A decoder created after the surface was re-attached has missed the profile
// header that libchiaki delivers only once. Queue the cached parameter sets
// first so the next IDR can be decoded instead of producing garbage frames.
static bool init_and_prime_decoder_locked(ArtemisChiakiVideoDecoder *decoder)
{
	if(!init_decoder_locked(decoder))
		return false;
	if(decoder->param_sets && decoder->param_sets_size)
	{
		queue_access_unit_locked(decoder, decoder->param_sets, decoder->param_sets_size, false);
		CHIAKI_LOGI(decoder->log, "Primed recreated decoder with %zu bytes of cached parameter sets",
			decoder->param_sets_size);
	}
	return true;
}

// Caller must hold decoder->codec_mutex. Stopping, joining and deleting the
// codec while holding the lock keeps video_sample() and set_surface() from
// racing with the teardown: the output thread never takes codec_mutex, so
// joining it here cannot deadlock. Previously the lock was dropped between
// signals, which let video_sample() recreate a decoder against a window that
// surfaceDestroyed was about to release (codec ended up in Released state and
// the resumed stream stayed black).
static void kill_decoder_locked(ArtemisChiakiVideoDecoder *decoder)
{
	AMediaCodec *codec_to_free = decoder->codec;
	if(!codec_to_free)
		return;

	atomic_store_explicit(&decoder->shutdown_output, true, memory_order_release);
	if(decoder->output_thread_started)
	{
		chiaki_thread_join(&decoder->output_thread, NULL);
		decoder->output_thread_started = false;
	}

	decoder->codec = NULL;
	AMediaCodec_stop(codec_to_free);
	AMediaCodec_delete(codec_to_free);
}

ChiakiErrorCode artemis_chiaki_video_decoder_init(
	ArtemisChiakiVideoDecoder *decoder,
	ChiakiLog *log,
	int32_t target_width,
	int32_t target_height,
	int32_t target_fps,
	ChiakiCodec codec)
{
	memset(decoder, 0, sizeof(*decoder));
	decoder->log = log;
	decoder->target_width = target_width;
	decoder->target_height = target_height;
	decoder->target_fps = target_fps > 0 ? target_fps : 60;
	decoder->frame_duration_us = 1000000ULL / (uint64_t)decoder->target_fps;
	decoder->target_codec = codec;
	atomic_init(&decoder->shutdown_output, false);

	ChiakiErrorCode err = chiaki_mutex_init(&decoder->codec_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
		return err;

	return CHIAKI_ERR_SUCCESS;
}

void artemis_chiaki_video_decoder_fini(ArtemisChiakiVideoDecoder *decoder)
{
	chiaki_mutex_lock(&decoder->codec_mutex);
	kill_decoder_locked(decoder);
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);

	free(decoder->param_sets);
	decoder->param_sets = NULL;
	decoder->param_sets_size = 0;
	chiaki_mutex_fini(&decoder->codec_mutex);
}

void artemis_chiaki_video_decoder_set_surface(ArtemisChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface)
{
	ANativeWindow *new_window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;

	chiaki_mutex_lock(&decoder->codec_mutex);

	if(!new_window)
	{
		// Release the window before killing the decoder so video_sample()
		// cannot create a fresh codec backed by a surface that is being torn
		// down while the activity moves to the background.
		if(decoder->window)
		{
			ANativeWindow_release(decoder->window);
			decoder->window = NULL;
		}
		kill_decoder_locked(decoder);
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	if(decoder->window == new_window && decoder->codec)
	{
		ANativeWindow_release(new_window);
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}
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
			kill_decoder_locked(decoder);
			init_and_prime_decoder_locked(decoder);
		}
	}
	else
	{
		init_and_prime_decoder_locked(decoder);
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

bool artemis_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user)
{
	(void)frames_lost;
	(void)frame_recovered;
	ArtemisChiakiVideoDecoder *decoder = (ArtemisChiakiVideoDecoder *)user;

	chiaki_mutex_lock(&decoder->codec_mutex);
	bool param_sets = is_parameter_set_buffer(decoder, buf, buf_size);
	if(param_sets)
	{
		remember_parameter_sets_locked(decoder, buf, buf_size);
		CHIAKI_LOGI(decoder->log, "Cached video parameter sets (%zu bytes)", buf_size);
	}

	if(!decoder->window)
	{
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return false; // Surface detached; IDR is requested again once it re-attaches
	}
	if(!decoder->codec)
	{
		if(!init_and_prime_decoder_locked(decoder))
		{
			chiaki_mutex_unlock(&decoder->codec_mutex);
			return false; // Surface not attached yet; signal frame not decoded so IDR is requested once ready
		}
	}

	if(decoder->log_next_sample)
	{
		decoder->log_next_sample = false;
		CHIAKI_LOGI(decoder->log, "First video sample for new decoder: %zu bytes, head=%02x %02x %02x %02x %02x %02x%s",
			buf_size, buf_size > 0 ? buf[0] : 0, buf_size > 1 ? buf[1] : 0, buf_size > 2 ? buf[2] : 0,
			buf_size > 3 ? buf[3] : 0, buf_size > 4 ? buf[4] : 0, buf_size > 5 ? buf[5] : 0,
			param_sets ? " (parameter sets)" : "");
	}

	bool queued = queue_access_unit_locked(decoder, buf, buf_size, true);
	chiaki_mutex_unlock(&decoder->codec_mutex);
	return queued;
}

static bool queue_access_unit_locked(ArtemisChiakiVideoDecoder *decoder, const uint8_t *buf, size_t buf_size, bool advance_pts)
{

	bool queued_all = true;
	uint64_t frame_pts = decoder->timestamp_cur;
	size_t offset = 0;
	while(offset < buf_size)
	{
		ssize_t buf_idx = AMediaCodec_dequeueInputBuffer(decoder->codec, 4000);
		if(buf_idx < 0)
		{
			CHIAKI_LOGW(decoder->log, "AMediaCodec_dequeueInputBuffer timeout/error: %zd", buf_idx);
			queued_all = false;
			break;
		}
		size_t input_buf_size = 0;
		uint8_t *input_buf = AMediaCodec_getInputBuffer(decoder->codec, (size_t)buf_idx, &input_buf_size);
		if(!input_buf || input_buf_size == 0)
		{
			AMediaCodec_queueInputBuffer(decoder->codec, (size_t)buf_idx, 0, 0, frame_pts, 0);
			queued_all = false;
			break;
		}
		size_t chunk = buf_size - offset;
		if(chunk > input_buf_size)
			chunk = input_buf_size;
		memcpy(input_buf, buf + offset, chunk);
		offset += chunk;

		media_status_t st = AMediaCodec_queueInputBuffer(
			decoder->codec, (size_t)buf_idx, 0, chunk, frame_pts, 0);
		if(st != AMEDIA_OK)
		{
			CHIAKI_LOGW(decoder->log, "AMediaCodec_queueInputBuffer failed: %d", (int)st);
			queued_all = false;
			break;
		}
	}
	if(queued_all && advance_pts)
	{
		decoder->timestamp_cur += decoder->frame_duration_us;
	}
	return queued_all;
}

static void *output_thread_func(void *arg)
{
	ArtemisChiakiVideoDecoder *decoder = (ArtemisChiakiVideoDecoder *)arg;
	// Boost output drain thread priority to urgent display (-8) to avoid SurfaceFlinger presentation jitter
	setpriority(PRIO_PROCESS, 0, -8);

	// Capture codec pointer once; kill_decoder_locked() always joins this thread before stopping/deleting codec.
	AMediaCodec *codec = decoder->codec;
	if(!codec)
		return NULL;

	AMediaCodecBufferInfo info;
	while(!atomic_load_explicit(&decoder->shutdown_output, memory_order_acquire))
	{
		ssize_t status = AMediaCodec_dequeueOutputBuffer(codec, &info, 4000);
		if(status >= 0)
		{
			// Drain any additional already-decoded frames with 0-timeout and discard superseded frames
			// so a jitter burst never builds persistent 1-3 frame display queue latency.
			ssize_t newest_idx = status;
			bool newest_has_data = (info.size != 0);
			while(!atomic_load_explicit(&decoder->shutdown_output, memory_order_acquire))
			{
				AMediaCodecBufferInfo next_info;
				ssize_t next_status = AMediaCodec_dequeueOutputBuffer(codec, &next_info, 0);
				if(next_status >= 0)
				{
					AMediaCodec_releaseOutputBuffer(codec, (size_t)newest_idx, false);
					newest_idx = next_status;
					newest_has_data = (next_info.size != 0);
				}
				else
				{
					break;
				}
			}
			if(newest_has_data)
			{
				int64_t now_ns = monotonic_time_ns();
				if(now_ns > 0)
					AMediaCodec_releaseOutputBufferAtTime(codec, (size_t)newest_idx, now_ns);
				else
					AMediaCodec_releaseOutputBuffer(codec, (size_t)newest_idx, true);
			}
			else
			{
				AMediaCodec_releaseOutputBuffer(codec, (size_t)newest_idx, false);
			}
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
