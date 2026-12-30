package com.limelight.remoteplay;

import com.limelight.preferences.PreferenceConfiguration;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class Ps5VideoCodecTest {
    @Test
    public void autoPrefersHevcWhenHardwareDecoderExists() {
        assertEquals(ChiakiNative.CODEC_H265,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_AUTO, true));
    }

    @Test
    public void autoFallsBackToH264WithoutHardwareDecoder() {
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_AUTO, false));
    }

    @Test
    public void explicitH265UsesHevcWhenHardwareDecoderExists() {
        assertEquals(ChiakiNative.CODEC_H265,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_H265, true));
    }

    @Test
    public void explicitH265FallsBackToH264WithoutHardwareDecoder() {
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_H265, false));
    }

    @Test
    public void explicitH264ForcesH264EvenWhenHevcIsAvailable() {
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_H264, true));
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve(PreferenceConfiguration.PS5_VIDEO_CODEC_H264, false));
    }

    @Test
    public void unknownPreferenceValueOnHevcCapableDeviceUsesAutoBehavior() {
        assertEquals(ChiakiNative.CODEC_H265,
                Ps5VideoCodec.resolve("something-unknown", true));
        assertEquals(ChiakiNative.CODEC_H265,
                Ps5VideoCodec.resolve(null, true));
    }

    @Test
    public void unknownPreferenceValueWithoutHardwareDecoderUsesH264() {
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve("something-unknown", false));
        assertEquals(ChiakiNative.CODEC_H264,
                Ps5VideoCodec.resolve(null, false));
    }
}
