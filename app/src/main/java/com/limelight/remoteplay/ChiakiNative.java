package com.limelight.remoteplay;

import android.content.Context;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.limelight.LimeLog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Enumeration;

/**
 * JNI bridge for PlayStation Remote Play powered by libchiaki (PSN holepunch + PIN-less
 * auto-registration + Takion/Senkusha streaming + AMediaCodec video + AAudio audio).
 */
public final class ChiakiNative {
    private static final String TAG = "ChiakiNative";

    // Event types emitted from chiaki_jni.c
    public static final int EVENT_CONNECTED = 1;
    public static final int EVENT_LOGIN_PIN_REQUEST = 2;
    public static final int EVENT_QUIT = 3;
    public static final int EVENT_RUMBLE = 4;
    public static final int EVENT_REGIST = 5;

    // Codec values matching ChiakiCodec
    public static final int CODEC_H264 = 0;
    public static final int CODEC_H265 = 1;
    public static final int CODEC_H265_HDR = 2;

    // Controller button bitmasks matching ChiakiControllerButton
    public static final int BUTTON_CROSS = 1 << 0;
    public static final int BUTTON_MOON = 1 << 1;      // Circle
    public static final int BUTTON_BOX = 1 << 2;       // Square
    public static final int BUTTON_PYRAMID = 1 << 3;   // Triangle
    public static final int BUTTON_DPAD_LEFT = 1 << 4;
    public static final int BUTTON_DPAD_RIGHT = 1 << 5;
    public static final int BUTTON_DPAD_UP = 1 << 6;
    public static final int BUTTON_DPAD_DOWN = 1 << 7;
    public static final int BUTTON_L1 = 1 << 8;
    public static final int BUTTON_R1 = 1 << 9;
    public static final int BUTTON_L3 = 1 << 10;
    public static final int BUTTON_R3 = 1 << 11;
    public static final int BUTTON_OPTIONS = 1 << 12;
    public static final int BUTTON_SHARE = 1 << 13;
    public static final int BUTTON_TOUCHPAD = 1 << 14;
    public static final int BUTTON_PS = 1 << 15;

    public interface SessionCallback {
        void onSessionEvent(int eventType, int reason, @Nullable String message);
        void onRumble(int left, int right);
        void onPsnRegistered(@Nullable String serverNickname,
                             @Nullable String serverMac,
                             @NonNull String registKeyHex,
                             @NonNull String rpKeyBase64,
                             int rpKeyType,
                             int target);
        void onNativeLog(int level, @NonNull String message);
    }

    private static volatile boolean sLibraryLoaded = false;
    private static volatile String sCaBundlePath = null;

    static {
        try {
            System.loadLibrary("chiaki-jni");
            sLibraryLoaded = true;
        } catch (UnsatisfiedLinkError e) {
            LimeLog.e(TAG, "Failed to load libchiaki-jni.so: " + e.getMessage());
            sLibraryLoaded = false;
        }
    }

    private ChiakiNative() {}

    public static boolean isLoaded() {
        return sLibraryLoaded;
    }

    /**
     * Exports Android's trusted system CA certificates into a PEM bundle inside app cache
     * and configures libcurl to verify PSN HTTPS/WebSocket connections against it.
     */
    public static synchronized void ensureCaBundle(@NonNull Context context) {
        if (!sLibraryLoaded) return;
        if (sCaBundlePath != null && new File(sCaBundlePath).length() > 1024) {
            nativeSetCaBundlePath(sCaBundlePath);
            return;
        }

        File outFile = new File(context.getApplicationContext().getCacheDir(), "artemis_psn_cacert.pem");
        try {
            KeyStore ks = KeyStore.getInstance("AndroidCAStore");
            ks.load(null, null);
            int count = 0;
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(outFile), StandardCharsets.US_ASCII)) {
                Enumeration<String> aliases = ks.aliases();
                while (aliases.hasMoreElements()) {
                    String alias = aliases.nextElement();
                    Certificate cert = ks.getCertificate(alias);
                    if (cert instanceof X509Certificate) {
                        String b64 = android.util.Base64.encodeToString(
                                cert.getEncoded(), android.util.Base64.NO_WRAP);
                        writer.write("-----BEGIN CERTIFICATE-----\n");
                        for (int i = 0; i < b64.length(); i += 64) {
                            writer.write(b64, i, Math.min(64, b64.length() - i));
                            writer.write('\n');
                        }
                        writer.write("-----END CERTIFICATE-----\n");
                        count++;
                    }
                }
            }
            if (count > 0) {
                sCaBundlePath = outFile.getAbsolutePath();
                nativeSetCaBundlePath(sCaBundlePath);
                LimeLog.i(TAG, "Exported " + count + " Android system CA certificates to " + sCaBundlePath);
            }
        } catch (IOException | RuntimeException | java.security.GeneralSecurityException e) {
            LimeLog.w(TAG, "Could not export Android CA bundle: " + e.getMessage());
        }
    }

    @Nullable
    public static native String nativeGenerateClientDuid();

    public static native void nativeSetCaBundlePath(@Nullable String path);

    public static native long nativeCreateAndStartSession(
            @Nullable String host,
            boolean isPs5,
            @Nullable String registKeyHex,
            @Nullable String morningBase64,
            int width,
            int height,
            int maxFps,
            int bitrateKbps,
            int codec,
            boolean usePsnHolepunch,
            boolean autoRegistOnly,
            @Nullable String psnAccessToken,
            @Nullable String psnClientDuidHex,
            @Nullable String consoleDuidHex,
            @Nullable String psnAccountIdBase64,
            @NonNull SessionCallback callback);

    public static native void nativeSetSurface(long handle, @Nullable Surface surface);

    public static native void nativeSetControllerState(
            long handle,
            int buttons,
            int l2State,
            int r2State,
            int leftX,
            int leftY,
            int rightX,
            int rightY);

    public static native void nativeSetLoginPin(long handle, @NonNull String pin);

    public static native void nativeGoHome(long handle);

    public static native void nativeRequestIdr(long handle);

    public static native boolean nativeWakeupLocal(@NonNull String host, @NonNull String registKeyHex, boolean isPs5);

    public static native void nativeStopAndDestroySession(long handle);
}
