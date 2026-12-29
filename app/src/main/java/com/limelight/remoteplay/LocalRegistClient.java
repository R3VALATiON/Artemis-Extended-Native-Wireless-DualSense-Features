package com.limelight.remoteplay;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.limelight.LimeLog;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android JNI wrapper for Chiaki-NG local PIN registration (UDP 9295 probe + TCP 9295
 * RPCrypt-encrypted HTTP/1.1 registration).
 */
public final class LocalRegistClient {
    private static final String TAG = "LocalRegistClient";

    public static final int TARGET_PS5 = 1000000;
    public static final int TARGET_PS4_GE_8 = 1000;
    public static final int TARGET_PS4_7 = 900;

    private static final boolean NATIVE_LOADED;

    static {
        boolean loaded;
        try {
            System.loadLibrary("chiaki-jni");
            loaded = true;
        } catch (Throwable t) {
            LimeLog.w(TAG, "Failed to load native chiaki-jni library: " + t.getMessage());
            loaded = false;
        }
        NATIVE_LOADED = loaded;
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ChiakiLocalRegist");
        t.setDaemon(true);
        return t;
    });

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private LocalRegistClient() {
    }

    public interface Callback {
        void onSuccess(RegistResult result);
        void onError(String message);
    }

    public static class RegistResult {
        public final boolean ok;
        @Nullable
        public final String error;
        @Nullable
        public final String nickname;
        @Nullable
        public final String serverMac;
        @Nullable
        public final String registKeyHex;
        @Nullable
        public final String rpKeyBase64;
        public final int rpKeyType;
        public final int target;

        public RegistResult(boolean ok,
                            @Nullable String error,
                            @Nullable String nickname,
                            @Nullable String serverMac,
                            @Nullable String registKeyHex,
                            @Nullable String rpKeyBase64,
                            int rpKeyType,
                            int target) {
            this.ok = ok;
            this.error = error;
            this.nickname = nickname;
            this.serverMac = serverMac;
            this.registKeyHex = registKeyHex;
            this.rpKeyBase64 = rpKeyBase64;
            this.rpKeyType = rpKeyType;
            this.target = target;
        }
    }

    public static boolean isNativeAvailable() {
        return NATIVE_LOADED;
    }

    private static native RegistResult registerLocalNative(String host,
                                                           int target,
                                                           byte[] psnAccountId,
                                                           int pin);

    /**
     * Validates inputs and executes local console registration asynchronously on a background
     * thread, delivering the result to {@code callback} on the Android main {@link Looper}.
     */
    public static void registerAsync(@Nullable String host,
                                     int target,
                                     @Nullable String psnAccountIdBase64,
                                     @Nullable String pin8Digits,
                                     @NonNull Callback callback) {
        final String trimmedHost = host != null ? host.trim() : "";
        if (trimmedHost.isEmpty()) {
            postError(callback, "Please enter your PlayStation's IP address.");
            return;
        }

        final byte[] accountIdBytes = decodePsnAccountId(psnAccountIdBase64);
        if (accountIdBytes == null) {
            postError(callback,
                    "PSN Account ID is invalid. Sign in to PSN or enter a valid 8-byte Base64 Account ID.");
            return;
        }

        final int pin = parsePin8Digits(pin8Digits);
        if (pin < 0) {
            postError(callback, "PIN must be exactly 8 numeric digits from your console's Link Device screen.");
            return;
        }

        if (!NATIVE_LOADED) {
            postError(callback, "Native Remote Play registration library is unavailable on this build.");
            return;
        }

        EXECUTOR.execute(() -> {
            RegistResult res;
            try {
                res = registerLocalNative(trimmedHost, target, accountIdBytes, pin);
            } catch (Throwable t) {
                LimeLog.e(TAG, "Native local registration threw exception: " + t.getMessage());
                postError(callback, mapSonyReasonToUserMessage(t.getMessage()));
                return;
            }

            if (res == null) {
                postError(callback, "Registration failed to return a result. Please try again.");
                return;
            }

            if (res.ok && res.registKeyHex != null && !res.registKeyHex.isEmpty()
                    && res.rpKeyBase64 != null && !res.rpKeyBase64.isEmpty()) {
                postSuccess(callback, res);
            } else {
                postError(callback, mapSonyReasonToUserMessage(res.error));
            }
        });
    }

    /**
     * Decodes a Base64-encoded PSN Account ID and verifies it represents exactly 8 bytes.
     * Package-private/public helper so callers and tests can validate inputs cleanly.
     */
    @Nullable
    static byte[] decodePsnAccountId(@Nullable String psnAccountIdBase64) {
        if (psnAccountIdBase64 == null) {
            return null;
        }
        String trimmed = psnAccountIdBase64.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            byte[] decoded = Base64.decode(trimmed, Base64.DEFAULT);
            return (decoded != null && decoded.length == 8) ? decoded : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Parses an exact 8-digit decimal PIN (00000000–99999999). Returns -1 if invalid.
     */
    static int parsePin8Digits(@Nullable String pin8Digits) {
        if (pin8Digits == null) {
            return -1;
        }
        String trimmed = pin8Digits.trim();
        if (trimmed.length() != 8) {
            return -1;
        }
        for (int i = 0; i < 8; i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Maps Sony Remote Play {@code RP-Application-Reason} hex codes and socket errors into clear,
     * plain-language guidance.
     */
    @NonNull
    public static String mapSonyReasonToUserMessage(@Nullable String rawError) {
        if (rawError == null || rawError.trim().isEmpty()) {
            return "Could not register with the PlayStation console. Check that the Link Device screen is open and try again.";
        }
        String lower = rawError.toLowerCase(Locale.US);

        if (lower.contains("80108bff") || lower.contains("80108b09")) {
            return "Registration was rejected by the console. Check that the 8-digit PIN is still open on the Link Device screen, your PSN Account ID matches the signed-in console user, and the right console type (PS5 / PS4) is selected.";
        }
        if (lower.contains("80108b10")) {
            return "Remote Play is currently busy or this device is already linked. Close any active Remote Play session on your PlayStation and try again.";
        }
        if (lower.contains("80108b02")) {
            return "Your PSN Account ID was rejected by the console. Sign in again with the same PlayStation Network account currently signed in on your console.";
        }
        if (lower.contains("80108b11")) {
            return "Console version mismatch. Try selecting a different console type (PS5, PS4 8.0+, or PS4 7.0) and registering again.";
        }
        if (lower.contains("connection refused") || lower.contains("econnrefused")) {
            return "The console refused the connection. Make sure your PlayStation is awake (not in Rest Mode), Remote Play is enabled, and the Link Device PIN screen is currently open.";
        }
        if (lower.contains("timed out") || lower.contains("timeout") || lower.contains("etimedout")) {
            return "Timed out reaching the console. Verify both devices are on the same local network and double-check the PlayStation's IP address.";
        }
        if (lower.contains("failed to resolve") || lower.contains("no supported ipv4/ipv6")) {
            return "Could not reach that address. Check the PlayStation's IP address and try again.";
        }
        if (lower.contains("http ")) {
            return "The console returned an unexpected error (" + rawError.trim() + "). Keep the Link Device screen open and try again.";
        }
        return rawError.trim();
    }

    private static void postSuccess(@NonNull Callback callback, @NonNull RegistResult result) {
        MAIN_HANDLER.post(() -> callback.onSuccess(result));
    }

    private static void postError(@NonNull Callback callback, @NonNull String message) {
        MAIN_HANDLER.post(() -> callback.onError(message));
    }
}
