// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Ultra-low-latency AAudio (API 27+) with OpenSL ES (API 21-26) fallback PCM audio output
// for PlayStation Remote Play (libchiaki).
// Features:
//  - Lock-free single-producer / single-consumer (SPSC) ring buffer (zero mutex in RT audio callback)
//  - Latency watermark trimming (~45 ms high-water -> ~15 ms target) so audio never drifts behind video
//  - AAudio EXCLUSIVE sharing mode (automatic fallback to SHARED) + 2x framesPerBurst buffer tuning
//  - Automatic AAudio stream reopen on audio route change / headset disconnect
//  - OpenSL ES low-latency fallback for Android 5.0-8.0 (API 21-26)

#include "chiaki_audio_output.h"

#include <aaudio/AAudio.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <algorithm>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <sys/system_properties.h>
#include <thread>
#include <vector>

namespace {

static int getAndroidApiLevel() {
	static int cached = 0;
	if (cached > 0) return cached;
	char prop[PROP_VALUE_MAX] = {0};
	if (__system_property_get("ro.build.version.sdk", prop) > 0) {
		cached = std::atoi(prop);
		if (cached > 0) return cached;
	}
	return 21;
}

struct AAudioApi {
	void *handle = nullptr;
	std::once_flag load_once;

	aaudio_result_t (*createStreamBuilder)(AAudioStreamBuilder **) = nullptr;
	void (*setDirection)(AAudioStreamBuilder *, aaudio_direction_t) = nullptr;
	void (*setPerformanceMode)(AAudioStreamBuilder *, aaudio_performance_mode_t) = nullptr;
	void (*setSharingMode)(AAudioStreamBuilder *, aaudio_sharing_mode_t) = nullptr;
	void (*setFormat)(AAudioStreamBuilder *, aaudio_format_t) = nullptr;
	void (*setChannelCount)(AAudioStreamBuilder *, int32_t) = nullptr;
	void (*setSampleRate)(AAudioStreamBuilder *, int32_t) = nullptr;
	void (*setUsage)(AAudioStreamBuilder *, aaudio_usage_t) = nullptr;
	void (*setDataCallback)(AAudioStreamBuilder *, AAudioStream_dataCallback, void *) = nullptr;
	void (*setErrorCallback)(AAudioStreamBuilder *, AAudioStream_errorCallback, void *) = nullptr;
	aaudio_result_t (*openStream)(AAudioStreamBuilder *, AAudioStream **) = nullptr;
	aaudio_result_t (*deleteBuilder)(AAudioStreamBuilder *) = nullptr;
	aaudio_result_t (*requestStart)(AAudioStream *) = nullptr;
	aaudio_result_t (*requestStop)(AAudioStream *) = nullptr;
	aaudio_result_t (*closeStream)(AAudioStream *) = nullptr;
	int32_t (*getFramesPerBurst)(AAudioStream *) = nullptr;
	int32_t (*getBufferCapacityInFrames)(AAudioStream *) = nullptr;
	aaudio_result_t (*setBufferSizeInFrames)(AAudioStream *, int32_t) = nullptr;
	aaudio_sharing_mode_t (*getSharingMode)(AAudioStream *) = nullptr;

	bool ensureLoaded() {
		std::call_once(load_once, [this]() {
			// AAudio was introduced in API 26 (Android 8.0), and callback stability improved in API 27 (8.1).
			if (getAndroidApiLevel() < 27) {
				return;
			}
			handle = dlopen("libaaudio.so", RTLD_NOW);
			if (!handle) return;
			createStreamBuilder = reinterpret_cast<decltype(createStreamBuilder)>(dlsym(handle, "AAudio_createStreamBuilder"));
			setDirection = reinterpret_cast<decltype(setDirection)>(dlsym(handle, "AAudioStreamBuilder_setDirection"));
			setPerformanceMode = reinterpret_cast<decltype(setPerformanceMode)>(dlsym(handle, "AAudioStreamBuilder_setPerformanceMode"));
			setSharingMode = reinterpret_cast<decltype(setSharingMode)>(dlsym(handle, "AAudioStreamBuilder_setSharingMode"));
			setFormat = reinterpret_cast<decltype(setFormat)>(dlsym(handle, "AAudioStreamBuilder_setFormat"));
			setChannelCount = reinterpret_cast<decltype(setChannelCount)>(dlsym(handle, "AAudioStreamBuilder_setChannelCount"));
			setSampleRate = reinterpret_cast<decltype(setSampleRate)>(dlsym(handle, "AAudioStreamBuilder_setSampleRate"));
			setUsage = reinterpret_cast<decltype(setUsage)>(dlsym(handle, "AAudioStreamBuilder_setUsage"));
			setDataCallback = reinterpret_cast<decltype(setDataCallback)>(dlsym(handle, "AAudioStreamBuilder_setDataCallback"));
			setErrorCallback = reinterpret_cast<decltype(setErrorCallback)>(dlsym(handle, "AAudioStreamBuilder_setErrorCallback"));
			openStream = reinterpret_cast<decltype(openStream)>(dlsym(handle, "AAudioStreamBuilder_openStream"));
			deleteBuilder = reinterpret_cast<decltype(deleteBuilder)>(dlsym(handle, "AAudioStreamBuilder_delete"));
			requestStart = reinterpret_cast<decltype(requestStart)>(dlsym(handle, "AAudioStream_requestStart"));
			requestStop = reinterpret_cast<decltype(requestStop)>(dlsym(handle, "AAudioStream_requestStop"));
			closeStream = reinterpret_cast<decltype(closeStream)>(dlsym(handle, "AAudioStream_close"));
			getFramesPerBurst = reinterpret_cast<decltype(getFramesPerBurst)>(dlsym(handle, "AAudioStream_getFramesPerBurst"));
			getBufferCapacityInFrames = reinterpret_cast<decltype(getBufferCapacityInFrames)>(dlsym(handle, "AAudioStream_getBufferCapacityInFrames"));
			setBufferSizeInFrames = reinterpret_cast<decltype(setBufferSizeInFrames)>(dlsym(handle, "AAudioStream_setBufferSizeInFrames"));
			getSharingMode = reinterpret_cast<decltype(getSharingMode)>(dlsym(handle, "AAudioStream_getSharingMode"));
			if (!createStreamBuilder || !openStream || !deleteBuilder || !requestStart || !closeStream || !setDataCallback) {
				dlclose(handle);
				handle = nullptr;
			}
		});
		return handle != nullptr;
	}
};

static AAudioApi g_aaudio;

/**
 * Lock-free single-producer / single-consumer (SPSC) ring buffer for int16 PCM samples.
 * Producer: libchiaki Opus decoder thread (push).
 * Consumer: real-time AAudio or OpenSL ES callback thread (pop) — never blocks or takes locks.
 * Supports low-latency catch-up trimming on the consumer side if buffered depth exceeds high_water.
 */
class LockFreePcmRingBuffer {
public:
	explicit LockFreePcmRingBuffer(size_t capacity_samples) {
		reset(capacity_samples, capacity_samples / 2, capacity_samples / 6);
	}

	// Must only be called while audio callback is stopped (configure/close)
	void reset(size_t capacity_samples, size_t high_water_samples, size_t target_samples) {
		size_t cap = std::max<size_t>(1024, capacity_samples + 1);
		buf_.assign(cap, 0);
		capacity_ = cap;
		high_water_ = std::min(high_water_samples, cap - 1);
		target_level_ = std::min(target_samples, high_water_);
		read_pos_.store(0, std::memory_order_relaxed);
		write_pos_.store(0, std::memory_order_relaxed);
	}

	void push(const int16_t *src, size_t count) {
		if (!src || count == 0 || capacity_ <= 1) return;
		const size_t cap = capacity_;
		size_t w = write_pos_.load(std::memory_order_relaxed);
		size_t r = read_pos_.load(std::memory_order_acquire);
		size_t used = (w >= r) ? (w - r) : (cap - r + w);
		size_t free_space = (cap - 1) - used;
		if (count > free_space) {
			// Drop incoming excess rather than mutating consumer's read_pos_ (keeps SPSC lock-free)
			if (free_space == 0) return;
			src += (count - free_space);
			count = free_space;
		}
		size_t first = std::min(count, cap - w);
		std::memcpy(buf_.data() + w, src, first * sizeof(int16_t));
		if (count > first) {
			std::memcpy(buf_.data(), src + first, (count - first) * sizeof(int16_t));
		}
		write_pos_.store((w + count) % cap, std::memory_order_release);
	}

	size_t pop(int16_t *dst, size_t count) {
		const size_t cap = capacity_;
		if (cap <= 1 || count == 0) {
			if (dst && count > 0) std::memset(dst, 0, count * sizeof(int16_t));
			return 0;
		}
		size_t r = read_pos_.load(std::memory_order_relaxed);
		size_t w = write_pos_.load(std::memory_order_acquire);
		size_t avail = (w >= r) ? (w - r) : (cap - r + w);

		// Low-latency drift catch-up: if network bursts caused audio backlog > high_water_ (~45 ms),
		// advance read_pos_ on the consumer thread down to target_level_ (~15 ms) so A/V stays tight.
		if (high_water_ > 0 && avail > high_water_ && avail > count + target_level_) {
			size_t skip = avail - (count + target_level_);
			// Keep stereo/multi-channel frame alignment (align to 2 samples)
			skip &= ~static_cast<size_t>(1);
			r = (r + skip) % cap;
			avail -= skip;
		}

		size_t to_read = std::min(count, avail);
		if (to_read > 0) {
			size_t first = std::min(to_read, cap - r);
			std::memcpy(dst, buf_.data() + r, first * sizeof(int16_t));
			if (to_read > first) {
				std::memcpy(dst + first, buf_.data(), (to_read - first) * sizeof(int16_t));
			}
			read_pos_.store((r + to_read) % cap, std::memory_order_release);
		}
		if (to_read < count) {
			std::memset(dst + to_read, 0, (count - to_read) * sizeof(int16_t));
		}
		return to_read;
	}

private:
	std::vector<int16_t> buf_;
	size_t capacity_ = 0;
	size_t high_water_ = 0;
	size_t target_level_ = 0;
	std::atomic<size_t> read_pos_{0};
	std::atomic<size_t> write_pos_{0};
};

class ArtemisChiakiAudioOutput {
public:
	explicit ArtemisChiakiAudioOutput(ChiakiLog *log)
		: log_(log), ring_(48000 * 2 / 10) {}

	~ArtemisChiakiAudioOutput() {
		destroyed_.store(true, std::memory_order_release);
		closeStream();
	}

	static aaudio_data_callback_result_t dataCallback(
		AAudioStream *stream,
		void *userData,
		void *audioData,
		int32_t numFrames) {
		(void)stream;
		auto *self = static_cast<ArtemisChiakiAudioOutput *>(userData);
		auto *out = static_cast<int16_t *>(audioData);
		self->ring_.pop(out, static_cast<size_t>(numFrames) * self->channels_);
		return AAUDIO_CALLBACK_RESULT_CONTINUE;
	}

	static void errorCallback(AAudioStream *stream, void *userData, aaudio_result_t error) {
		(void)stream;
		auto *self = static_cast<ArtemisChiakiAudioOutput *>(userData);
		if (!self || self->destroyed_.load(std::memory_order_acquire)) return;
		if (error == AAUDIO_ERROR_DISCONNECTED) {
			// Signal async reopen on next audio frame push (never call AAudio close from errorCallback thread)
			self->needs_reopen_.store(true, std::memory_order_release);
		}
	}

	void configure(uint32_t channels, uint32_t rate) {
		std::lock_guard<std::mutex> lock(stream_mutex_);
		closeStreamLocked();
		channels_ = channels > 0 ? channels : 2;
		rate_ = rate > 0 ? rate : 48000;
		needs_reopen_.store(false, std::memory_order_release);

		// 100 ms ring capacity, 45 ms high-water trim threshold, 15 ms target steady depth
		size_t samples_per_sec = static_cast<size_t>(rate_) * channels_;
		ring_.reset(
			samples_per_sec / 10,          // 100 ms capacity
			(samples_per_sec * 45) / 1000, // 45 ms high-water
			(samples_per_sec * 15) / 1000  // 15 ms catch-up target
		);

		if (startAAudioLocked()) {
			return;
		}
		if (startOpenSlEsLocked()) {
			return;
		}
		CHIAKI_LOGW(log_, "Neither AAudio nor OpenSL ES could start; audio muted");
	}

	void pushFrames(const int16_t *buf, size_t samples_per_channel) {
		if (!buf || samples_per_channel == 0) return;
		if (needs_reopen_.exchange(false, std::memory_order_acq_rel)) {
			// Reopen stream cleanly on producer thread after route change (e.g. Bluetooth/headphones)
			std::lock_guard<std::mutex> lock(stream_mutex_);
			if (!destroyed_.load(std::memory_order_acquire)) {
				CHIAKI_LOGI(log_, "Audio route changed (AAUDIO_ERROR_DISCONNECTED); reopening audio stream");
				closeStreamLocked();
				if (!startAAudioLocked()) {
					startOpenSlEsLocked();
				}
			}
		}
		ring_.push(buf, samples_per_channel * channels_);
	}

private:
	bool openAAudioWithModeLocked(aaudio_sharing_mode_t sharing_mode) {
		AAudioStreamBuilder *builder = nullptr;
		aaudio_result_t r = g_aaudio.createStreamBuilder(&builder);
		if (r != AAUDIO_OK || !builder) {
			return false;
		}

		if (g_aaudio.setDirection) g_aaudio.setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
		if (g_aaudio.setPerformanceMode) g_aaudio.setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
		if (g_aaudio.setSharingMode) g_aaudio.setSharingMode(builder, sharing_mode);
		if (g_aaudio.setFormat) g_aaudio.setFormat(builder, AAUDIO_FORMAT_PCM_I16);
		if (g_aaudio.setChannelCount) g_aaudio.setChannelCount(builder, static_cast<int32_t>(channels_));
		if (g_aaudio.setSampleRate) g_aaudio.setSampleRate(builder, static_cast<int32_t>(rate_));
		if (g_aaudio.setUsage) g_aaudio.setUsage(builder, AAUDIO_USAGE_GAME);
		g_aaudio.setDataCallback(builder, &ArtemisChiakiAudioOutput::dataCallback, this);
		if (g_aaudio.setErrorCallback) {
			g_aaudio.setErrorCallback(builder, &ArtemisChiakiAudioOutput::errorCallback, this);
		}

		r = g_aaudio.openStream(builder, &stream_);
		g_aaudio.deleteBuilder(builder);
		if (r != AAUDIO_OK || !stream_) {
			stream_ = nullptr;
			return false;
		}

		// Tune HAL buffer size to 2x framesPerBurst for lowest stable latency
		if (g_aaudio.getFramesPerBurst && g_aaudio.setBufferSizeInFrames) {
			int32_t burst = g_aaudio.getFramesPerBurst(stream_);
			if (burst > 0) {
				int32_t target = burst * 2;
				if (g_aaudio.getBufferCapacityInFrames) {
					int32_t cap = g_aaudio.getBufferCapacityInFrames(stream_);
					if (cap > 0 && target > cap) target = cap;
				}
				g_aaudio.setBufferSizeInFrames(stream_, target);
			}
		}

		r = g_aaudio.requestStart(stream_);
		if (r != AAUDIO_OK) {
			if (g_aaudio.closeStream) g_aaudio.closeStream(stream_);
			stream_ = nullptr;
			return false;
		}

		int32_t burst = g_aaudio.getFramesPerBurst ? g_aaudio.getFramesPerBurst(stream_) : 0;
		aaudio_sharing_mode_t actual_mode = g_aaudio.getSharingMode ? g_aaudio.getSharingMode(stream_) : sharing_mode;
		CHIAKI_LOGI(log_, "AAudio output started: %u ch @ %u Hz (mode=%s, burst=%d)",
			channels_, rate_,
			actual_mode == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
			burst);
		return true;
	}

	bool startAAudioLocked() {
		if (!g_aaudio.ensureLoaded()) {
			return false;
		}
		// Prefer EXCLUSIVE (MMAP direct-to-DSP) first, automatically falling back to SHARED
		if (openAAudioWithModeLocked(AAUDIO_SHARING_MODE_EXCLUSIVE)) {
			return true;
		}
		return openAAudioWithModeLocked(AAUDIO_SHARING_MODE_SHARED);
	}

	static void slBufferCallback(SLAndroidSimpleBufferQueueItf bq, void *context) {
		auto *self = static_cast<ArtemisChiakiAudioOutput *>(context);
		if (!self || self->sl_stopping_.load(std::memory_order_acquire)) {
			return;
		}
		size_t idx = self->sl_next_buf_;
		self->sl_next_buf_ = (idx + 1) % kSlNumBuffers;
		auto &buf = self->sl_buffers_[idx];
		self->ring_.pop(buf.data(), buf.size());
		(*bq)->Enqueue(bq, buf.data(), static_cast<SLuint32>(buf.size() * sizeof(int16_t)));
	}

	bool startOpenSlEsLocked() {
		sl_stopping_.store(false, std::memory_order_release);

		SLresult res = slCreateEngine(&sl_engine_obj_, 0, nullptr, 0, nullptr, nullptr);
		if (res != SL_RESULT_SUCCESS || !sl_engine_obj_) {
			CHIAKI_LOGE(log_, "OpenSL ES slCreateEngine failed: %u", (unsigned)res);
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_engine_obj_)->Realize(sl_engine_obj_, SL_BOOLEAN_FALSE);
		if (res != SL_RESULT_SUCCESS) {
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_engine_obj_)->GetInterface(sl_engine_obj_, SL_IID_ENGINE, &sl_engine_);
		if (res != SL_RESULT_SUCCESS || !sl_engine_) {
			closeOpenSlLocked();
			return false;
		}

		res = (*sl_engine_)->CreateOutputMix(sl_engine_, &sl_output_mix_obj_, 0, nullptr, nullptr);
		if (res != SL_RESULT_SUCCESS || !sl_output_mix_obj_) {
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_output_mix_obj_)->Realize(sl_output_mix_obj_, SL_BOOLEAN_FALSE);
		if (res != SL_RESULT_SUCCESS) {
			closeOpenSlLocked();
			return false;
		}

		SLDataLocator_AndroidSimpleBufferQueue loc_bufq = {
			SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
			kSlNumBuffers
		};
		SLuint32 channel_mask = (channels_ == 1)
			? SL_SPEAKER_FRONT_CENTER
			: (SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT);
		SLDataFormat_PCM format_pcm = {
			SL_DATAFORMAT_PCM,
			channels_,
			rate_ * 1000u,
			SL_PCMSAMPLEFORMAT_FIXED_16,
			SL_PCMSAMPLEFORMAT_FIXED_16,
			channel_mask,
			SL_BYTEORDER_LITTLEENDIAN
		};
		SLDataSource audio_src = {&loc_bufq, &format_pcm};

		SLDataLocator_OutputMix loc_outmix = {SL_DATALOCATOR_OUTPUTMIX, sl_output_mix_obj_};
		SLDataSink audio_snk = {&loc_outmix, nullptr};

		const SLInterfaceID ids[2] = {SL_IID_BUFFERQUEUE, SL_IID_ANDROIDCONFIGURATION};
		const SLboolean req[2] = {SL_BOOLEAN_TRUE, SL_BOOLEAN_FALSE};
		res = (*sl_engine_)->CreateAudioPlayer(
			sl_engine_, &sl_player_obj_, &audio_src, &audio_snk, 2, ids, req);
		if (res != SL_RESULT_SUCCESS || !sl_player_obj_) {
			CHIAKI_LOGE(log_, "OpenSL ES CreateAudioPlayer failed: %u", (unsigned)res);
			closeOpenSlLocked();
			return false;
		}

		// Request low-latency media performance mode on Android 5-8 before Realize
		SLAndroidConfigurationItf android_cfg = nullptr;
		if ((*sl_player_obj_)->GetInterface(sl_player_obj_, SL_IID_ANDROIDCONFIGURATION, &android_cfg) == SL_RESULT_SUCCESS && android_cfg) {
			SLint32 stream_type = SL_ANDROID_STREAM_MEDIA;
			(*android_cfg)->SetConfiguration(android_cfg, SL_ANDROID_KEY_STREAM_TYPE, &stream_type, sizeof(stream_type));
#ifdef SL_ANDROID_KEY_PERFORMANCE_MODE
			SLuint32 perf_mode = SL_ANDROID_PERFORMANCE_LATENCY;
			(*android_cfg)->SetConfiguration(android_cfg, SL_ANDROID_KEY_PERFORMANCE_MODE, &perf_mode, sizeof(perf_mode));
#endif
		}

		res = (*sl_player_obj_)->Realize(sl_player_obj_, SL_BOOLEAN_FALSE);
		if (res != SL_RESULT_SUCCESS) {
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_player_obj_)->GetInterface(sl_player_obj_, SL_IID_PLAY, &sl_play_);
		if (res != SL_RESULT_SUCCESS || !sl_play_) {
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_player_obj_)->GetInterface(sl_player_obj_, SL_IID_BUFFERQUEUE, &sl_bufq_);
		if (res != SL_RESULT_SUCCESS || !sl_bufq_) {
			closeOpenSlLocked();
			return false;
		}
		res = (*sl_bufq_)->RegisterCallback(sl_bufq_, &ArtemisChiakiAudioOutput::slBufferCallback, this);
		if (res != SL_RESULT_SUCCESS) {
			closeOpenSlLocked();
			return false;
		}

		// 5 ms PCM chunks per buffer x 2 buffers = 10 ms queue depth (e.g. 240 frames * 2 ch @ 48 kHz)
		size_t samples_per_buf = std::max<size_t>(240 * channels_, (static_cast<size_t>(rate_) / 200) * channels_);
		sl_next_buf_ = 0;
		for (size_t i = 0; i < kSlNumBuffers; ++i) {
			sl_buffers_[i].assign(samples_per_buf, 0);
			(*sl_bufq_)->Enqueue(
				sl_bufq_,
				sl_buffers_[i].data(),
				static_cast<SLuint32>(sl_buffers_[i].size() * sizeof(int16_t)));
		}

		res = (*sl_play_)->SetPlayState(sl_play_, SL_PLAYSTATE_PLAYING);
		if (res != SL_RESULT_SUCCESS) {
			CHIAKI_LOGE(log_, "OpenSL ES SetPlayState(PLAYING) failed: %u", (unsigned)res);
			closeOpenSlLocked();
			return false;
		}
		CHIAKI_LOGI(log_, "OpenSL ES fallback output started: %u ch @ %u Hz", channels_, rate_);
		return true;
	}

	void closeOpenSlLocked() {
		sl_stopping_.store(true, std::memory_order_release);
		if (sl_play_) {
			(*sl_play_)->SetPlayState(sl_play_, SL_PLAYSTATE_STOPPED);
		}
		if (sl_bufq_) {
			(*sl_bufq_)->Clear(sl_bufq_);
		}
		if (sl_player_obj_) {
			(*sl_player_obj_)->Destroy(sl_player_obj_);
			sl_player_obj_ = nullptr;
			sl_play_ = nullptr;
			sl_bufq_ = nullptr;
		}
		if (sl_output_mix_obj_) {
			(*sl_output_mix_obj_)->Destroy(sl_output_mix_obj_);
			sl_output_mix_obj_ = nullptr;
		}
		if (sl_engine_obj_) {
			(*sl_engine_obj_)->Destroy(sl_engine_obj_);
			sl_engine_obj_ = nullptr;
			sl_engine_ = nullptr;
		}
	}

	void closeStream() {
		std::lock_guard<std::mutex> lock(stream_mutex_);
		closeStreamLocked();
	}

	void closeStreamLocked() {
		if (stream_) {
			if (g_aaudio.requestStop) g_aaudio.requestStop(stream_);
			if (g_aaudio.closeStream) g_aaudio.closeStream(stream_);
			stream_ = nullptr;
		}
		closeOpenSlLocked();
	}

	static constexpr size_t kSlNumBuffers = 2;

	ChiakiLog *log_;
	std::mutex stream_mutex_;
	AAudioStream *stream_ = nullptr;
	SLObjectItf sl_engine_obj_ = nullptr;
	SLEngineItf sl_engine_ = nullptr;
	SLObjectItf sl_output_mix_obj_ = nullptr;
	SLObjectItf sl_player_obj_ = nullptr;
	SLPlayItf sl_play_ = nullptr;
	SLAndroidSimpleBufferQueueItf sl_bufq_ = nullptr;
	std::vector<int16_t> sl_buffers_[kSlNumBuffers];
	size_t sl_next_buf_ = 0;
	std::atomic<bool> sl_stopping_{false};
	std::atomic<bool> destroyed_{false};
	std::atomic<bool> needs_reopen_{false};
	uint32_t channels_ = 2;
	uint32_t rate_ = 48000;
	LockFreePcmRingBuffer ring_;
};

} // namespace

extern "C" {

void *artemis_chiaki_audio_output_new(ChiakiLog *log) {
	return new ArtemisChiakiAudioOutput(log);
}

void artemis_chiaki_audio_output_free(void *audio_output) {
	delete static_cast<ArtemisChiakiAudioOutput *>(audio_output);
}

void artemis_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output) {
	if (!audio_output) return;
	static_cast<ArtemisChiakiAudioOutput *>(audio_output)->configure(channels, rate);
}

void artemis_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output) {
	if (!audio_output) return;
	static_cast<ArtemisChiakiAudioOutput *>(audio_output)->pushFrames(buf, samples_count);
}

}
