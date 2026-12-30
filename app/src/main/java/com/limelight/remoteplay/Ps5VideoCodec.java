package com.limelight.remoteplay;

import com.limelight.preferences.PreferenceConfiguration;

/**
 * Translates the user's PS5 Remote Play video codec setting into the codec id passed to
 * the bundled Chiaki core for a new session.
 */
public final class Ps5VideoCodec {
    private Ps5VideoCodec() {
    }

    /**
     * @param preferenceValue one of {@link PreferenceConfiguration#PS5_VIDEO_CODEC_AUTO},
     *                        {@link PreferenceConfiguration#PS5_VIDEO_CODEC_H265} or
     *                        {@link PreferenceConfiguration#PS5_VIDEO_CODEC_H264}
     * @param hardwareHevcAvailable whether this device exposes a hardware HEVC decoder
     * @return a {@link ChiakiNative#CODEC_H264} or {@link ChiakiNative#CODEC_H265} value.
     * H.265 is only returned when hardware HEVC decoding is available; every other
     * combination, including an explicit H.265 choice on incompatible hardware and
     * unrecognised values, uses H.264.
     */
    public static int resolve(String preferenceValue, boolean hardwareHevcAvailable) {
        if (!hardwareHevcAvailable) {
            return ChiakiNative.CODEC_H264;
        }
        if (PreferenceConfiguration.PS5_VIDEO_CODEC_H264.equals(preferenceValue)) {
            return ChiakiNative.CODEC_H264;
        }
        // "auto" and explicit "h265" both use HEVC when the device can hardware-decode it.
        return ChiakiNative.CODEC_H265;
    }
}
