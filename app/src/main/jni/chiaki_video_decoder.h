// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef ARTEMIS_CHIAKI_VIDEO_DECODER_H
#define ARTEMIS_CHIAKI_VIDEO_DECODER_H

#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdatomic.h>

#include <chiaki/common.h>
#include <chiaki/thread.h>
#include <chiaki/log.h>

typedef struct AMediaCodec AMediaCodec;
typedef struct ANativeWindow ANativeWindow;

typedef struct artemis_chiaki_video_decoder_t
{
	ChiakiLog *log;
	ChiakiMutex codec_mutex;
	AMediaCodec *codec;
	ANativeWindow *window;
	uint64_t timestamp_cur;
	uint64_t frame_duration_us;
	ChiakiThread output_thread;
	bool output_thread_started;
	atomic_bool shutdown_output;
	// Last VPS/SPS/PPS access unit delivered by libchiaki (its profile header).
	// libchiaki only hands it over once per profile, so keep a copy to prime a
	// decoder that is recreated after the activity returns from background.
	uint8_t *param_sets;
	size_t param_sets_size;
	bool log_next_sample;
	int32_t target_width;
	int32_t target_height;
	int32_t target_fps;
	ChiakiCodec target_codec;
} ArtemisChiakiVideoDecoder;

ChiakiErrorCode artemis_chiaki_video_decoder_init(
	ArtemisChiakiVideoDecoder *decoder,
	ChiakiLog *log,
	int32_t target_width,
	int32_t target_height,
	int32_t target_fps,
	ChiakiCodec codec);
void artemis_chiaki_video_decoder_fini(ArtemisChiakiVideoDecoder *decoder);
void artemis_chiaki_video_decoder_set_surface(ArtemisChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface);
bool artemis_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user);

#endif
