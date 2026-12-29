// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef ARTEMIS_CHIAKI_AUDIO_OUTPUT_H
#define ARTEMIS_CHIAKI_AUDIO_OUTPUT_H

#include <chiaki/log.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

void *artemis_chiaki_audio_output_new(ChiakiLog *log);
void artemis_chiaki_audio_output_free(void *audio_output);
void artemis_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output);
void artemis_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output);

#ifdef __cplusplus
}
#endif

#endif
