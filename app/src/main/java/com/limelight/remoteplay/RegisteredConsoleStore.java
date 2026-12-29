package com.limelight.remoteplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.limelight.LimeLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Persistent store for locally registered PlayStation consoles and their Remote Play credentials.
 * Uses AndroidX {@link EncryptedSharedPreferences} on API 23+ with a safe {@code MODE_PRIVATE}
 * {@link SharedPreferences} fallback on API 21-22 or unavailable Keystore environments.
 */
public class RegisteredConsoleStore {
    private static final String TAG = "RegisteredConsoleStore";
    static final String PREFS_NAME = "artemis_remoteplay_consoles";
    private static final String KEY_CONSOLES_JSON = "consoles_json_v1";

    private final SharedPreferences prefs;

    public static class RegisteredConsole {
        public final String id;
        public final String nickname;
        public final String hostAddress;
        public final String serverMac;
        public final int target;
        public final String registKeyHex;
        public final String rpKeyBase64;
        public final int rpKeyType;
        public final String psnAccountIdBase64;
        public final long registeredAtMs;
        public final String psnDuid;

        public RegisteredConsole(@Nullable String id,
                                 @Nullable String nickname,
                                 @Nullable String hostAddress,
                                 @Nullable String serverMac,
                                 int target,
                                 @Nullable String registKeyHex,
                                 @Nullable String rpKeyBase64,
                                 int rpKeyType,
                                 @Nullable String psnAccountIdBase64,
                                 long registeredAtMs) {
            this(id, nickname, hostAddress, serverMac, target, registKeyHex, rpKeyBase64,
                    rpKeyType, psnAccountIdBase64, registeredAtMs, null);
        }

        public RegisteredConsole(@Nullable String id,
                                 @Nullable String nickname,
                                 @Nullable String hostAddress,
                                 @Nullable String serverMac,
                                 int target,
                                 @Nullable String registKeyHex,
                                 @Nullable String rpKeyBase64,
                                 int rpKeyType,
                                 @Nullable String psnAccountIdBase64,
                                 long registeredAtMs,
                                 @Nullable String psnDuid) {
            String normMac = normalizeMac(serverMac);
            String normHost = normalizeHost(hostAddress);
            String normDuid = normalizeDuid(psnDuid);
            String resolvedId = (id != null && !id.trim().isEmpty())
                    ? id.trim()
                    : (!normMac.isEmpty() ? normMac : (!normDuid.isEmpty() ? normDuid : normHost));

            this.id = resolvedId;
            this.nickname = nickname != null ? nickname.trim() : "";
            this.hostAddress = normHost;
            this.serverMac = normMac;
            this.target = target;
            this.registKeyHex = registKeyHex != null ? registKeyHex.trim().toLowerCase(Locale.US) : "";
            this.rpKeyBase64 = rpKeyBase64 != null ? rpKeyBase64.trim() : "";
            this.rpKeyType = rpKeyType;
            this.psnAccountIdBase64 = psnAccountIdBase64 != null ? psnAccountIdBase64.trim() : "";
            this.registeredAtMs = registeredAtMs > 0 ? registeredAtMs : System.currentTimeMillis();
            this.psnDuid = normDuid;
        }

        public boolean isPs5() {
            return target >= LocalRegistClient.TARGET_PS5;
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("nickname", nickname);
            obj.put("hostAddress", hostAddress);
            obj.put("serverMac", serverMac);
            obj.put("target", target);
            obj.put("registKeyHex", registKeyHex);
            obj.put("rpKeyBase64", rpKeyBase64);
            obj.put("rpKeyType", rpKeyType);
            obj.put("psnAccountIdBase64", psnAccountIdBase64);
            obj.put("registeredAtMs", registeredAtMs);
            obj.put("psnDuid", psnDuid);
            return obj;
        }

        @Nullable
        static RegisteredConsole fromJson(@Nullable JSONObject obj) {
            if (obj == null) {
                return null;
            }
            String id = obj.optString("id", "");
            String host = obj.optString("hostAddress", "");
            String mac = obj.optString("serverMac", "");
            String duid = obj.optString("psnDuid", "");
            if (id.isEmpty() && host.isEmpty() && mac.isEmpty() && duid.isEmpty()) {
                return null;
            }
            return new RegisteredConsole(
                    id,
                    obj.optString("nickname", ""),
                    host,
                    mac,
                    obj.optInt("target", LocalRegistClient.TARGET_PS5),
                    obj.optString("registKeyHex", ""),
                    obj.optString("rpKeyBase64", ""),
                    obj.optInt("rpKeyType", 0),
                    obj.optString("psnAccountIdBase64", ""),
                    obj.optLong("registeredAtMs", 0L),
                    duid
            );
        }
    }

    public RegisteredConsoleStore(@NonNull Context context) {
        this.prefs = openPrefsSafely(context);
    }

    static SharedPreferences openPrefsSafely(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                String masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
                return EncryptedSharedPreferences.create(
                        PREFS_NAME,
                        masterKey,
                        appContext,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            } catch (Throwable t) {
                LimeLog.w(TAG, "EncryptedSharedPreferences unavailable; falling back to private SharedPreferences: "
                        + t.getMessage());
            }
        }
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public synchronized void save(@NonNull RegisteredConsole console) {
        List<RegisteredConsole> list = loadInternal();
        String targetId = console.id;
        String targetMac = normalizeMac(console.serverMac);
        String targetHost = normalizeHost(console.hostAddress);
        String targetDuid = normalizeDuid(console.psnDuid);

        List<RegisteredConsole> updated = new ArrayList<>(list.size() + 1);
        for (RegisteredConsole existing : list) {
            boolean sameId = !targetId.isEmpty() && targetId.equalsIgnoreCase(existing.id);
            boolean sameMac = !targetMac.isEmpty() && targetMac.equals(normalizeMac(existing.serverMac));
            boolean sameDuid = !targetDuid.isEmpty() && targetDuid.equals(normalizeDuid(existing.psnDuid));
            boolean sameHostOnly = targetMac.isEmpty()
                    && targetDuid.isEmpty()
                    && !targetHost.isEmpty()
                    && targetHost.equalsIgnoreCase(normalizeHost(existing.hostAddress));
            if (sameId || sameMac || sameDuid || sameHostOnly) {
                continue;
            }
            updated.add(existing);
        }
        updated.add(console);
        persistInternal(updated);
    }

    @Nullable
    public synchronized RegisteredConsole findByDuid(@Nullable String duid) {
        String norm = normalizeDuid(duid);
        if (norm.isEmpty()) {
            return null;
        }
        for (RegisteredConsole console : loadInternal()) {
            if (norm.equals(normalizeDuid(console.psnDuid))
                    || norm.equals(normalizeDuid(console.id))) {
                return console;
            }
        }
        return null;
    }

    @Nullable
    public synchronized RegisteredConsole findByNickname(@Nullable String nickname) {
        if (nickname == null || nickname.trim().isEmpty()) {
            return null;
        }
        String norm = nickname.trim().toLowerCase(Locale.US);
        for (RegisteredConsole console : loadInternal()) {
            if (norm.equals(console.nickname.trim().toLowerCase(Locale.US))) {
                return console;
            }
        }
        return null;
    }

    public static String normalizeDuid(@Nullable String duid) {
        if (duid == null) return "";
        return duid.trim().replaceAll("[^0-9a-fA-F]", "").toLowerCase(Locale.US);
    }

    @Nullable
    public synchronized RegisteredConsole findByAddress(@Nullable String hostAddress) {
        String normHost = normalizeHost(hostAddress);
        if (normHost.isEmpty()) {
            return null;
        }
        for (RegisteredConsole console : loadInternal()) {
            if (normHost.equalsIgnoreCase(normalizeHost(console.hostAddress))) {
                return console;
            }
        }
        return null;
    }

    @Nullable
    public synchronized RegisteredConsole findByMac(@Nullable String mac) {
        String normMac = normalizeMac(mac);
        if (normMac.isEmpty()) {
            return null;
        }
        for (RegisteredConsole console : loadInternal()) {
            if (normMac.equals(normalizeMac(console.serverMac))
                    || normMac.equals(normalizeMac(console.id))) {
                return console;
            }
        }
        return null;
    }

    @NonNull
    public synchronized List<RegisteredConsole> getAll() {
        List<RegisteredConsole> list = loadInternal();
        Collections.sort(list, new Comparator<RegisteredConsole>() {
            @Override
            public int compare(RegisteredConsole a, RegisteredConsole b) {
                return Long.compare(b.registeredAtMs, a.registeredAtMs);
            }
        });
        return list;
    }

    public synchronized void remove(@Nullable String id) {
        if (id == null || id.trim().isEmpty()) {
            return;
        }
        String trimmed = id.trim();
        String normMac = normalizeMac(trimmed);
        List<RegisteredConsole> list = loadInternal();
        List<RegisteredConsole> remaining = new ArrayList<>(list.size());
        boolean changed = false;

        for (RegisteredConsole console : list) {
            boolean matchId = trimmed.equalsIgnoreCase(console.id);
            boolean matchMac = !normMac.isEmpty() && normMac.equals(normalizeMac(console.serverMac));
            if (matchId || matchMac) {
                changed = true;
            } else {
                remaining.add(console);
            }
        }
        if (changed) {
            persistInternal(remaining);
        }
    }

    public synchronized void clear() {
        prefs.edit().remove(KEY_CONSOLES_JSON).apply();
    }

    private List<RegisteredConsole> loadInternal() {
        String raw = prefs.getString(KEY_CONSOLES_JSON, null);
        List<RegisteredConsole> result = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                RegisteredConsole c = RegisteredConsole.fromJson(arr.optJSONObject(i));
                if (c != null) {
                    result.add(c);
                }
            }
        } catch (JSONException e) {
            LimeLog.w(TAG, "Failed to parse stored registered consoles JSON: " + e.getMessage());
        }
        return result;
    }

    private void persistInternal(@NonNull List<RegisteredConsole> consoles) {
        JSONArray arr = new JSONArray();
        for (RegisteredConsole console : consoles) {
            try {
                arr.put(console.toJson());
            } catch (JSONException e) {
                LimeLog.w(TAG, "Skipping unserializable registered console entry: " + e.getMessage());
            }
        }
        prefs.edit().putString(KEY_CONSOLES_JSON, arr.toString()).apply();
    }

    @NonNull
    static String normalizeMac(@Nullable String mac) {
        if (mac == null) {
            return "";
        }
        StringBuilder hex = new StringBuilder(12);
        for (int i = 0; i < mac.length(); i++) {
            char c = mac.charAt(i);
            if ((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')) {
                hex.append(Character.toUpperCase(c));
            } else if (c != ':' && c != '-' && c != ' ' && c != '\t') {
                return "";
            }
        }
        if (hex.length() != 12) {
            return "";
        }
        return hex.substring(0, 2) + ":" + hex.substring(2, 4) + ":" + hex.substring(4, 6)
                + ":" + hex.substring(6, 8) + ":" + hex.substring(8, 10) + ":" + hex.substring(10, 12);
    }

    @NonNull
    static String normalizeHost(@Nullable String hostAddress) {
        return hostAddress == null ? "" : hostAddress.trim();
    }
}
