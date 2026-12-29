// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
// Low-latency AAudio (API 27+) with OpenSL ES (API 21-26) fallback PCM audio output
// for PlayStation Remote Play (libchiaki).
// Dynamically resolves AAudio symbols via dlopen/dlsym so minSdk 21 stays compatible.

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
#include <vector>

namespace {

static int getAndroidApiLevel() {
	char prop[PROP_VALUE_MAX] = {0};
	if (__system_property_get("ro.build.version.sdk", prop) > 0) {
		return std::atoi(prop);
	}
	return 21;
}

struct AAudioApi {
	void *handle = nullptr;
	bool loaded = false;

	aaudio_result_t (*createStreamBuilder)(AAudioStreamBuilder **) = nullptr;
	void (*setDirection)(AAudioStreamBuilder *, aaudio_direction_t) = nullptr;
	void (*setPerformanceMode)(AAudioStreamBuilder *, aaudio_performance_mode_t) = nullptr;
	void (*setSharingMode)(AAudioStreamBuilder *, aaudio_sharing_mode_t) = nullptr;
	void (*setFormat)(AAudioStreamBuilder *, aaudio_format_t) = nullptr;
	void (*setChannelCount)(AAudioStreamBuilder *, int32_t) = nullptr;
	void (*setSampleRate)(AAudioStreamBuilder *, int32_t) = nullptr;
	void (*setUsage)(AAudioStreamBuilder *, aaudio_usage_t) = nullptr;
	void (*setDataCallback)(AAudioStreamBuilder *, AAudioStream_dataCallback, void *) = nullptr;
	aaudio_result_t (*openStream)(AAudioStreamBuilder *, AAudioStream **) = nullptr;
	aaudio_result_t (*deleteBuilder)(AAudioStreamBuilder *) = nullptr;
	aaudio_result_t (*requestStart)(AAudioStream *) = nullptr;
	aaudio_result_t (*requestStop)(AAudioStream *) = nullptr;
	aaudio_result_t (*closeStream)(AAudioStream *) = nullptr;

	bool ensureLoaded() {
		if (loaded) return handle != nullptr;
		loaded = true;
		// AAudio was introduced in API 26 (Android 8.0), and callback stability improved in API 27 (8.1).
		// Prefer OpenSL ES on API < 27 for maximum reliability on older Android devices.
		if (getAndroidApiLevel() < 27) {
			return false;
		}
		handle = dlopen("libaaudio.so", RTLD_NOW);
		if (!handle) return false;
		createStreamBuilder = reinterpret_cast<decltype(createStreamBuilder)>(dlsym(handle, "AAudio_createStreamBuilder"));
		setDirection = reinterpret_cast<decltype(setDirection)>(dlsym(handle, "AAudioStreamBuilder_setDirection"));
		setPerformanceMode = reinterpret_cast<decltype(setPerformanceMode)>(dlsym(handle, "AAudioStreamBuilder_setPerformanceMode"));
		setSharingMode = reinterpret_cast<decltype(setSharingMode)>(dlsym(handle, "AAudioStreamBuilder_setSharingMode"));
		setFormat = reinterpret_cast<decltype(setFormat)>(dlsym(handle, "AAudioStreamBuilder_setFormat"));
		setChannelCount = reinterpret_cast<decltype(setChannelCount)>(dlsym(handle, "AAudioStreamBuilder_setChannelCount"));
		setSampleRate = reinterpret_cast<decltype(setSampleRate)>(dlsym(handle, "AAudioStreamBuilder_setSampleRate"));
		setUsage = reinterpret_cast<decltype(setUsage)>(dlsym(handle, "AAudioStreamBuilder_setUsage"));
		setDataCallback = reinterpret_cast<decltype(setDataCallback)>(dlsym(handle, "AAudioStreamBuilder_setDataCallback"));
		openStream = reinterpret_cast<decltype(openStream)>(dlsym(handle, "AAudioStreamBuilder_openStream"));
		deleteBuilder = reinterpret_cast<decltype(deleteBuilder)>(dlsym(handle, "AAudioStreamBuilder_delete"));
		requestStart = reinterpret_cast<decltype(requestStart)>(dlsym(handle, "AAudioStream_requestStart"));
		requestStop = reinterpret_cast<decltype(requestStop)>(dlsym(handle, "AAudioStream_requestStop"));
		closeStream = reinterpret_cast<decltype(closeStream)>(dlsym(handle, "AAudioStream_close"));
		if (!createStreamBuilder || !openStream || !deleteBuilder || !requestStart || !closeStream || !setDataCallback) {
			dlclose(handle);
			handle = nullptr;
			return false;
		}
		return true;
	}
};

static AAudioApi g_aaudio;

class PcmRingBuffer {
public:
	explicit PcmRingBuffer(size_t capacity_samples)
		: buf_(capacity_samples, 0), capacity_(capacity_samples) {}

	void reset(size_t capacity_samples) {
		std::lock_guard<std::mutex> lock(mutex_);
		buf_.assign(capacity_samples, 0);
		capacity_ = capacity_samples;
		read_pos_ = 0;
		write_pos_ = 0;
		size_ = 0;
	}

	void push(const int16_t *src, size_t count) {
		std::lock_guard<std::mutex> lock(mutex_);
		if (capacity_ == 0 || count == 0) return;
		if (count >= capacity_) {
			src += (count - capacity_);
			count = capacity_;
			read_pos_ = 0;
			write_pos_ = 0;
			size_ = 0;
		}
		if (size_ + count > capacity_) {
			size_t drop = (size_ + count) - capacity_;
			read_pos_ = (read_pos_ + drop) % capacity_;
			size_ -= drop;
		}
		size_t first = std::min(count, capacity_ - write_pos_);
		std::memcpy(buf_.data() + write_pos_, src, first * sizeof(int16_t));
		if (count > first) {
			std::memcpy(buf_.data(), src + first, (count - first) * sizeof(int16_t));
		}
		write_pos_ = (write_pos_ + count) % capacity_;
		size_ += count;
	}

	size_t pop(int16_t *dst, size_t count) {
		std::lock_guard<std::mutex> lock(mutex_);
		size_t avail = std::min(count, size_);
		if (avail > 0) {
			size_t first = std::min(avail, capacity_ - read_pos_);
			std::memcpy(dst, buf_.data() + read_pos_, first * sizeof(int16_t));
			if (avail > first) {
				std::memcpy(dst + first, buf_.data(), (avail - first) * sizeof(int16_t));
			}
			read_pos_ = (read_pos_ + avail) % capacity_;
			size_ -= avail;
		}
		if (avail < count) {
			std::memset(dst + avail, 0, (count - avail) * sizeof(int16_t));
		}
		return avail;
	}

private:
	std::mutex mutex_;
	std::vector<int16_t> buf_;
	size_t capacity_ = 0;
	size_t read_pos_ = 0;
	size_t write_pos_ = 0;
	size_t size_ = 0;
};

class ArtemisChiakiAudioOutput {
public:
	explicit ArtemisChiakiAudioOutput(ChiakiLog *log)
		: log_(log), ring_(48000 * 2 / 4) {}

	~ArtemisChiakiAudioOutput() {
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

	void configure(uint32_t channels, uint32_t rate) {
		std::lock_guard<std::mutex> lock(stream_mutex_);
		closeStreamLocked();
		channels_ = channels > 0 ? channels : 2;
		rate_ = rate > 0 ? rate : 48000;
		ring_.reset(static_cast<size_t>(rate_) * channels_ / 4);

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
		ring_.push(buf, samples_per_channel * channels_);
	}

private:
	bool startAAudioLocked() {
		if (!g_aaudio.ensureLoaded()) {
			return false;
		}

		AAudioStreamBuilder *builder = nullptr;
		aaudio_result_t r = g_aaudio.createStreamBuilder(&builder);
		if (r != AAUDIO_OK || !builder) {
			CHIAKI_LOGE(log_, "AAudio_createStreamBuilder failed: %d", (int)r);
			return false;
		}

		if (g_aaudio.setDirection) g_aaudio.setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
		if (g_aaudio.setPerformanceMode) g_aaudio.setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
		if (g_aaudio.setSharingMode) g_aaudio.setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
		if (g_aaudio.setFormat) g_aaudio.setFormat(builder, AAUDIO_FORMAT_PCM_I16);
		if (g_aaudio.setChannelCount) g_aaudio.setChannelCount(builder, static_cast<int32_t>(channels_));
		if (g_aaudio.setSampleRate) g_aaudio.setSampleRate(builder, static_cast<int32_t>(rate_));
		if (g_aaudio.setUsage) g_aaudio.setUsage(builder, AAUDIO_USAGE_GAME);
		g_aaudio.setDataCallback(builder, &ArtemisChiakiAudioOutput::dataCallback, this);

		r = g_aaudio.openStream(builder, &stream_);
		g_aaudio.deleteBuilder(builder);
		if (r != AAUDIO_OK || !stream_) {
			CHIAKI_LOGE(log_, "AAudio openStream failed: %d", (int)r);
			stream_ = nullptr;
			return false;
		}

		r = g_aaudio.requestStart(stream_);
		if (r != AAUDIO_OK) {
			CHIAKI_LOGE(log_, "AAudio requestStart failed: %d", (int)r);
			closeStreamLocked();
			return false;
		}
		CHIAKI_LOGI(log_, "AAudio output started: %u ch @ %u Hz", channels_, rate_);
		return true;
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

		const SLInterfaceID ids[1] = {SL_IID_BUFFERQUEUE};
		const SLboolean req[1] = {SL_BOOLEAN_TRUE};
		res = (*sl_engine_)->CreateAudioPlayer(
			sl_engine_, &sl_player_obj_, &audio_src, &audio_snk, 1, ids, req);
		if (res != SL_RESULT_SUCCESS || !sl_player_obj_) {
			CHIAKI_LOGE(log_, "OpenSL ES CreateAudioPlayer failed: %u", (unsigned)res);
			closeOpenSlLocked();
			return false;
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

		// 10 ms PCM chunks per buffer (e.g. 480 frames * 2 ch = 960 samples @ 48 kHz)
		size_t samples_per_buf = std::max<size_t>(256, (static_cast<size_t>(rate_) / 100) * channels_);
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

	static constexpr size_t kSlNumBuffers = 3;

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
	uint32_t channels_ = 2;
	uint32_t rate_ = 48000;
	PcmRingBuffer ring_;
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
