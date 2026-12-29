package com.limelight.psn;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.limelight.LimeLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.Credentials;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * PSN OAuth 2.0 token, Account ID, and cloud console discovery provider for
 * Artemis PlayStation Remote Play (matching Chiaki-NG's Sony Remote Play OAuth flow).
 *
 * <p>Flow:
 * <ol>
 *   <li>User signs in via {@link PsnLoginActivity} (in-app WebView or system browser) at
 *       {@link #AUTHORIZE_URL} with {@link #REDIRECT_URI}.</li>
 *   <li>Authorization code ({@code ?code=...}) is captured automatically on redirect or via
 *       manual URL/code paste ({@link #extractCodeFromInput(String)}).</li>
 *   <li>Code is exchanged at {@link #TOKEN_URL} with Basic auth ({@code CLIENT_ID:CLIENT_SECRET}),
 *       followed by {@code GET TOKEN_URL/<access_token>} to obtain Sony's 64-bit decimal
 *       {@code user_id} and optional {@code online_id}, which is converted to the 8-byte
 *       little-endian Base64 {@code psn_account_id_b64} required by PS4/PS5 registration.</li>
 *   <li>Subsequent launches reuse the cached access token or silently refresh via
 *       {@code grant_type=refresh_token}. Credentials stored by older/mismatched OAuth clients
 *       are rejected via {@link #KEY_OAUTH_CLIENT_ID} so users re-authenticate cleanly.</li>
 * </ol>
 */
public class PsnTokenProvider
{
    private static final String TAG = "PsnTokenProvider";

    // Sony PS Remote Play OAuth 2.0 endpoints & credentials (Chiaki-NG parity).
    public static final String AUTHORIZE_URL =
            "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize";
    public static final String TOKEN_URL =
            "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/token";
    public static final String CLOUD_CLIENTS_URL =
            "https://web.np.playstation.com/api/cloudAssistedNavigation/v2/users/me/clients?platform=PS5&includeFields=device&limit=10&offset=0";

    public static final String CLIENT_ID = "ba495a24-818c-472b-b12d-ff231c1b5745";
    private static final String CLIENT_SECRET = "mvaiZkRsAsI1IBkY";
    public static final String REDIRECT_URI = "https://remoteplay.dl.playstation.net/remoteplay/redirect";
    public static final String SCOPE =
            "psn:clientapp referenceDataService:countryConfig.read pushNotification:webSocket.desktop.connect sessionManager:remotePlaySession.system.update";

    // SharedPreferences store (shared with RemotePlayLocalActivity, RemotePlayInternetActivity, RemotePlayPsnProvider).
    public static final String PREFS_NAME = "artemis_psn_tokens";
    public static final String KEY_ACCESS_TOKEN = "access_token";
    public static final String KEY_REFRESH_TOKEN = "refresh_token";
    public static final String KEY_TOKEN_TYPE = "token_type";
    public static final String KEY_EXPIRES_AT_MS = "expires_at_ms";
    public static final String KEY_REFRESH_EXPIRES_AT_MS = "refresh_expires_at_ms";
    public static final String KEY_SCOPE = "scope";
    public static final String KEY_ID_TOKEN = "id_token";
    public static final String KEY_OAUTH_CLIENT_ID = "oauth_client_id";
    public static final String KEY_PSN_USER_ID = "psn_user_id";
    public static final String KEY_PSN_ONLINE_ID = "psn_online_id";
    public static final String KEY_PSN_ACCOUNT_ID_B64 = "psn_account_id_b64";
    public static final String KEY_CLIENT_DUID = "psn_client_duid";
    public static final String KEY_TOKEN_HAS_DUID = "psn_token_has_duid";

    private static final String CLIENT_DUID_PREFIX = "0000000700410080";
    private static final int CLIENT_DUID_RANDOM_BYTES = 16;
    private static final int CLIENT_DUID_TOTAL_LENGTH = 48;
    private static final BigInteger MAX_UINT64 = new BigInteger("18446744073709551615");

    // Small skew so we refresh before the token actually expires.
    private static final long REFRESH_LEAD_MS = TimeUnit.MINUTES.toMillis(2);

    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();

    private final Context context;
    private final OkHttpClient http;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    public interface PsnAuthListener
    {
        void onPsnAuthenticated(PsnTokens tokens);
        void onPsnError(String error);
    }

    public interface PsnConsolesListener
    {
        void onPsnConsolesLoaded(List<PsnConsoleDevice> consoles);
        void onPsnConsolesError(String error);
    }

    public static class PsnTokens
    {
        public final String accessToken;
        @Nullable
        public final String refreshToken;
        public final String tokenType;
        public final long expiresAtMs;
        public final long refreshExpiresAtMs;
        public final String scope;
        @Nullable
        public final String idToken;
        @Nullable
        public final String userId;
        @Nullable
        public final String onlineId;
        @Nullable
        public final String accountIdBase64;

        public PsnTokens(String accessToken, @Nullable String refreshToken, String tokenType,
                         long expiresInSec, long refreshExpiresInSec, String scope,
                         @Nullable String idToken)
        {
            this(accessToken, refreshToken, tokenType,
                    computeExpiryMs(expiresInSec),
                    computeExpiryMs(refreshExpiresInSec),
                    scope, idToken, null, null, null, true);
        }

        public PsnTokens(String accessToken, @Nullable String refreshToken, String tokenType,
                         long expiresInSec, long refreshExpiresInSec, String scope,
                         @Nullable String idToken, @Nullable String userId,
                         @Nullable String onlineId, @Nullable String accountIdBase64)
        {
            this(accessToken, refreshToken, tokenType,
                    computeExpiryMs(expiresInSec),
                    computeExpiryMs(refreshExpiresInSec),
                    scope, idToken, userId, onlineId, accountIdBase64, true);
        }

        private PsnTokens(String accessToken, @Nullable String refreshToken, String tokenType,
                          long expiresAtMs, long refreshExpiresAtMs, String scope,
                          @Nullable String idToken, @Nullable String userId,
                          @Nullable String onlineId, @Nullable String accountIdBase64,
                          boolean absoluteTimestamps)
        {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.tokenType = tokenType != null && !tokenType.isEmpty() ? tokenType : "Bearer";
            this.expiresAtMs = expiresAtMs;
            this.refreshExpiresAtMs = refreshExpiresAtMs;
            this.scope = scope != null && !scope.isEmpty() ? scope : SCOPE;
            this.idToken = idToken;
            this.userId = userId;
            this.onlineId = onlineId;
            this.accountIdBase64 = accountIdBase64;
        }

        private static long computeExpiryMs(long expiresInSec)
        {
            return expiresInSec > 0 ? System.currentTimeMillis() + expiresInSec * 1000L : 0L;
        }

        static PsnTokens fromStored(String accessToken, @Nullable String refreshToken, String tokenType,
                                    long expiresAtMs, long refreshExpiresAtMs,
                                    String scope, @Nullable String idToken,
                                    @Nullable String userId, @Nullable String onlineId,
                                    @Nullable String accountIdBase64)
        {
            return new PsnTokens(accessToken, refreshToken, tokenType,
                    expiresAtMs, refreshExpiresAtMs, scope, idToken,
                    userId, onlineId, accountIdBase64, true);
        }

        PsnTokens withAccountInfo(@Nullable String userId, @Nullable String onlineId,
                                  @Nullable String accountIdBase64)
        {
            return new PsnTokens(
                    this.accessToken,
                    this.refreshToken,
                    this.tokenType,
                    this.expiresAtMs,
                    this.refreshExpiresAtMs,
                    this.scope,
                    this.idToken,
                    userId != null && !userId.isEmpty() ? userId : this.userId,
                    onlineId != null && !onlineId.isEmpty() ? onlineId : this.onlineId,
                    accountIdBase64 != null && !accountIdBase64.isEmpty() ? accountIdBase64 : this.accountIdBase64,
                    true);
        }

        /** True if the access token is still valid (with a small lead margin). */
        public boolean accessTokenValid()
        {
            return accessToken != null && !accessToken.isEmpty()
                    && expiresAtMs > 0
                    && System.currentTimeMillis() < expiresAtMs - REFRESH_LEAD_MS;
        }

        /** True if a refresh token is present and not yet expired. */
        public boolean refreshTokenUsable()
        {
            return refreshToken != null && !refreshToken.isEmpty()
                    && (refreshExpiresAtMs <= 0
                        || System.currentTimeMillis() < refreshExpiresAtMs - REFRESH_LEAD_MS);
        }
    }

    /**
     * PlayStation console entry returned by Sony's cloudAssistedNavigation API.
     */
    public static class PsnConsoleDevice
    {
        public final String duid;
        public final String name;
        public final String platform;
        public final boolean remotePlayEnabled;

        public PsnConsoleDevice(String duid, String name, String platform, boolean remotePlayEnabled)
        {
            this.duid = duid != null ? duid : "";
            this.name = name != null ? name : "";
            this.platform = platform != null && !platform.isEmpty() ? platform : "PS5";
            this.remotePlayEnabled = remotePlayEnabled;
        }
    }

    private static final class AccountInfo
    {
        final String userId;
        @Nullable
        final String onlineId;
        final String accountIdBase64;

        AccountInfo(String userId, @Nullable String onlineId, String accountIdBase64)
        {
            this.userId = userId;
            this.onlineId = onlineId;
            this.accountIdBase64 = accountIdBase64;
        }
    }

    /**
     * Opens the PSN token SharedPreferences safely across API 21–36 and broken/emulator Keystores.
     * Uses EncryptedSharedPreferences (AES256_GCM) on API 23+ when available, and falls back
     * cleanly to private SharedPreferences if API < 23 or Keystore initialization fails.
     */
    public static SharedPreferences openPrefsSafely(Context context)
    {
        Context appContext = context.getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        {
            try
            {
                String masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
                return EncryptedSharedPreferences.create(
                        PREFS_NAME, masterKey, appContext,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            }
            catch (Throwable t)
            {
                LimeLog.w(TAG, "EncryptedSharedPreferences unavailable; falling back to private SharedPreferences: "
                        + t.getMessage());
            }
        }
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /**
     * Builds the exact Chiaki-NG / Sony PS Remote Play OAuth 2.0 authorize URL for
     * WebView or system browser sign-in.
     * Includes a client {@code duid} parameter as required by Sony's push-notification
     * WebSocket and PSN holepunch Remote Play session endpoints.
     */
    public static String buildBrowserAuthorizeUrl()
    {
        return buildBrowserAuthorizeUrl(generateClientDuid());
    }

    /**
     * Builds the Sony PS Remote Play OAuth 2.0 authorize URL bound to a specific
     * 48-char lowercase hex client {@code duid}.
     */
    public static String buildBrowserAuthorizeUrl(@Nullable String clientDuid)
    {
        String duid = (clientDuid != null && clientDuid.length() == CLIENT_DUID_TOTAL_LENGTH
                && clientDuid.startsWith(CLIENT_DUID_PREFIX) && isLowercaseHex(clientDuid))
                ? clientDuid
                : generateClientDuid();
        String locale = resolveRequestLocale();
        return AUTHORIZE_URL + "?"
                + "service_entity=" + urlEncode("urn:service-entity:psn")
                + "&response_type=code"
                + "&client_id=" + urlEncode(CLIENT_ID)
                + "&redirect_uri=" + urlEncode(REDIRECT_URI)
                + "&scope=" + urlEncode(SCOPE)
                + "&duid=" + urlEncode(duid)
                + "&request_locale=" + urlEncode(locale)
                + "&ui=pr"
                + "&service_logo=ps"
                + "&layout_type=popup"
                + "&smcid=remoteplay"
                + "&prompt=always"
                + "&PlatformPrivacyWs1=minimal";
    }

    /**
     * Builds the OAuth authorize URL bound to this device's persistent client DUID.
     */
    @NonNull
    public synchronized String buildAuthorizeUrl()
    {
        return buildBrowserAuthorizeUrl(getOrCreateClientDuid());
    }

    /**
     * Generates a fresh 48-character lowercase hex client DUID matching Chiaki-NG's
     * {@code chiaki_holepunch_generate_client_device_uid}.
     */
    @NonNull
    public static String generateClientDuid()
    {
        byte[] randomBytes = new byte[CLIENT_DUID_RANDOM_BYTES];
        new SecureRandom().nextBytes(randomBytes);
        return CLIENT_DUID_PREFIX + bytesToLowerHex(randomBytes);
    }

    /**
     * Returns true if the currently stored PSN token was issued with a bound client DUID
     * (required by Sony's push-notification WebSocket for PSN holepunch / auto-registration).
     */
    public synchronized boolean isTokenHolepunchReady()
    {
        return isStoredClientCurrent() && prefs.getBoolean(KEY_TOKEN_HAS_DUID, false);
    }

    private static String resolveRequestLocale()
    {
        Locale loc = Locale.getDefault();
        if (loc == null)
        {
            return "en_US";
        }
        String language = loc.getLanguage();
        String country = loc.getCountry();
        if (language == null || language.isEmpty())
        {
            return "en_US";
        }
        if (country == null || country.isEmpty())
        {
            return "en".equalsIgnoreCase(language) ? "en_US" : language.toLowerCase(Locale.US);
        }
        return language.toLowerCase(Locale.US) + "_" + country.toUpperCase(Locale.US);
    }

    private static String urlEncode(String value)
    {
        try
        {
            // Use %20 for spaces rather than '+' so Sony's OAuth query parser matches Chiaki-NG.
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        }
        catch (UnsupportedEncodingException e)
        {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Extracts an OAuth 2.0 authorization code from either a full redirect URL
     * (e.g. {@code https://remoteplay.dl.playstation.net/remoteplay/redirect?code=...}
     * or custom scheme redirect URLs) or a raw pasted authorization code token.
     */
    @Nullable
    public static String extractCodeFromInput(@Nullable String input)
    {
        if (input == null)
        {
            return null;
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty())
        {
            return null;
        }

        if (trimmed.contains("://") || trimmed.contains("?") || trimmed.contains("code="))
        {
            String candidate = trimmed;
            if (!candidate.contains("://") && !candidate.startsWith("?"))
            {
                candidate = "https://placeholder.local/?" + candidate;
            }
            try
            {
                Uri uri = Uri.parse(candidate);
                String code = uri.getQueryParameter("code");
                if (code != null && !code.trim().isEmpty())
                {
                    return code.trim();
                }
            }
            catch (Exception ignored)
            {
            }
            // Also check fragment (#code=...) just in case.
            int hashIdx = trimmed.indexOf('#');
            if (hashIdx >= 0 && hashIdx + 1 < trimmed.length())
            {
                try
                {
                    Uri fragUri = Uri.parse("https://placeholder.local/?" + trimmed.substring(hashIdx + 1));
                    String code = fragUri.getQueryParameter("code");
                    if (code != null && !code.trim().isEmpty())
                    {
                        return code.trim();
                    }
                }
                catch (Exception ignored)
                {
                }
            }
            return null;
        }

        // Accept a raw code token if the user pasted just the code value (no spaces/URL chars).
        if (!trimmed.contains(" ") && !trimmed.contains("\n") && !trimmed.contains("\r")
                && !trimmed.contains("://") && !trimmed.contains("&") && !trimmed.contains("/"))
        {
            return trimmed;
        }
        return null;
    }

    /**
     * Converts Sony's unsigned 64-bit decimal {@code user_id} string into an 8-byte
     * little-endian representation and encodes it with {@link Base64#NO_WRAP}.
     *
     * <p>API-21 safe (uses {@link BigInteger} and {@link android.util.Base64}).
     *
     * @throws IllegalArgumentException if {@code userIdDecimal} is null, empty, non-decimal,
     *                                  negative, or exceeds uint64 max ({@code 2^64 - 1}).
     */
    @NonNull
    public static String encodeAccountIdBase64(String userIdDecimal)
    {
        if (userIdDecimal == null)
        {
            throw new IllegalArgumentException("user_id must not be null");
        }
        String trimmed = userIdDecimal.trim();
        if (trimmed.isEmpty())
        {
            throw new IllegalArgumentException("user_id must not be empty");
        }
        for (int i = 0; i < trimmed.length(); i++)
        {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9')
            {
                throw new IllegalArgumentException("user_id must be an unsigned decimal integer");
            }
        }

        BigInteger value;
        try
        {
            value = new BigInteger(trimmed, 10);
        }
        catch (NumberFormatException e)
        {
            throw new IllegalArgumentException("Invalid decimal user_id", e);
        }

        if (value.signum() < 0 || value.compareTo(MAX_UINT64) > 0)
        {
            throw new IllegalArgumentException("user_id out of unsigned 64-bit range");
        }

        byte[] le = new byte[8];
        BigInteger remaining = value;
        for (int i = 0; i < 8; i++)
        {
            le[i] = (byte) (remaining.intValue() & 0xFF);
            remaining = remaining.shiftRight(8);
        }
        return Base64.encodeToString(le, Base64.NO_WRAP);
    }

    /**
     * Parses Sony's {@code cloudAssistedNavigation/v2/users/me/clients} JSON response
     * into a list of {@link PsnConsoleDevice}.
     */
    @NonNull
    public static List<PsnConsoleDevice> parseCloudClientsJson(String json)
    {
        List<PsnConsoleDevice> result = new ArrayList<>();
        if (json == null || json.trim().isEmpty())
        {
            return result;
        }
        try
        {
            JSONObject root = new JSONObject(json);
            JSONArray clients = root.optJSONArray("clients");
            if (clients == null)
            {
                return result;
            }
            for (int i = 0; i < clients.length(); i++)
            {
                JSONObject client = clients.optJSONObject(i);
                if (client == null)
                {
                    continue;
                }
                String duid = client.optString("duid", "").trim();
                if (duid.isEmpty())
                {
                    continue;
                }
                JSONObject deviceObj = client.optJSONObject("device");
                String name = "";
                String platform = client.optString("platform", "").trim();
                boolean remotePlayEnabled = false;

                if (deviceObj != null)
                {
                    name = deviceObj.optString("name", "").trim();
                    if (platform.isEmpty())
                    {
                        platform = deviceObj.optString("platform", "").trim();
                    }
                    if (platform.isEmpty())
                    {
                        platform = deviceObj.optString("model", "").trim();
                    }
                    JSONArray enabledFeatures = deviceObj.optJSONArray("enabledFeatures");
                    if (enabledFeatures != null)
                    {
                        for (int j = 0; j < enabledFeatures.length(); j++)
                        {
                            String feature = enabledFeatures.optString(j, "");
                            if ("remotePlay".equals(feature))
                            {
                                remotePlayEnabled = true;
                                break;
                            }
                        }
                    }
                }
                if (platform.isEmpty())
                {
                    platform = "PS5";
                }
                if (name.isEmpty())
                {
                    name = platform;
                }
                result.add(new PsnConsoleDevice(duid, name, platform, remotePlayEnabled));
            }
        }
        catch (JSONException e)
        {
            LimeLog.w(TAG, "Failed to parse PSN cloud clients JSON: " + e.getMessage());
        }
        return result;
    }

    public PsnTokenProvider(Context context)
    {
        this(context, openPrefsSafely(context), new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build());
    }

    // Package-private constructor for unit testing with custom prefs / HTTP client.
    PsnTokenProvider(Context context, SharedPreferences prefs, OkHttpClient http)
    {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
        this.http = http;
    }

    /**
     * Returns true if credentials belonging to the current {@link #CLIENT_ID} are stored
     * locally and either the access token is still valid or the refresh token is usable.
     * Safe to call on the main thread.
     */
    public synchronized boolean hasStoredCredentials()
    {
        if (!isStoredClientCurrent())
        {
            return false;
        }
        PsnTokens tokens = loadTokens();
        return tokens != null && (tokens.accessTokenValid() || tokens.refreshTokenUsable());
    }

    /**
     * Returns the currently cached access token WITHOUT performing network I/O.
     * Returns {@code null} if credentials were stored by a different OAuth client ID.
     */
    @Nullable
    public synchronized String getCachedAccessToken()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        PsnTokens tokens = loadTokens();
        if (tokens != null && tokens.accessToken != null && !tokens.accessToken.isEmpty())
        {
            return tokens.accessToken;
        }
        return null;
    }

    /**
     * Returns the cached 8-byte little-endian Base64 PSN Account ID without network I/O.
     */
    @Nullable
    public synchronized String getCachedAccountIdBase64()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        return nonEmptyOrNull(prefs.getString(KEY_PSN_ACCOUNT_ID_B64, null));
    }

    /**
     * Returns the cached PSN Online ID (if returned by Sony's token info endpoint).
     */
    @Nullable
    public synchronized String getCachedOnlineId()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        return nonEmptyOrNull(prefs.getString(KEY_PSN_ONLINE_ID, null));
    }

    /**
     * Returns the cached unsigned 64-bit decimal PSN {@code user_id}.
     */
    @Nullable
    public synchronized String getCachedUserId()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        return nonEmptyOrNull(prefs.getString(KEY_PSN_USER_ID, null));
    }

    /**
     * Returns a persistent 48-character lowercase hex client DUID formatted as
     * {@code "0000000700410080"} + 16 {@link SecureRandom} bytes in lowercase hex.
     */
    @NonNull
    public synchronized String getOrCreateClientDuid()
    {
        String existing = prefs.getString(KEY_CLIENT_DUID, null);
        if (existing != null
                && existing.length() == CLIENT_DUID_TOTAL_LENGTH
                && existing.startsWith(CLIENT_DUID_PREFIX)
                && isLowercaseHex(existing))
        {
            return existing;
        }

        String duid = generateClientDuid();
        prefs.edit().putString(KEY_CLIENT_DUID, duid).apply();
        return duid;
    }

    /**
     * Returns currently valid tokens, silently refreshing if needed and populating
     * {@code userId}/{@code onlineId}/{@code accountIdBase64} via Sony's token info
     * endpoint if missing. May perform blocking network I/O — call from a background thread.
     */
    @Nullable
    public synchronized PsnTokens getValidTokens()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        PsnTokens tokens = loadTokens();
        if (tokens == null)
        {
            return null;
        }

        PsnTokens active = null;
        if (tokens.accessTokenValid())
        {
            active = tokens;
        }
        else if (tokens.refreshTokenUsable() && tokens.refreshToken != null)
        {
            try
            {
                PsnTokens refreshed = refreshTokensBlocking(tokens.refreshToken);
                active = refreshed.withAccountInfo(tokens.userId, tokens.onlineId, tokens.accountIdBase64);
                saveTokens(active);
            }
            catch (IOException | JSONException e)
            {
                LimeLog.e(TAG, "Silent PSN token refresh failed", e);
                return null;
            }
        }
        else
        {
            return null;
        }

        if (active.accountIdBase64 == null || active.accountIdBase64.isEmpty())
        {
            try
            {
                AccountInfo info = fetchAccountInfoBlocking(active.accessToken);
                active = active.withAccountInfo(info.userId, info.onlineId, info.accountIdBase64);
                saveTokens(active);
            }
            catch (Exception e)
            {
                LimeLog.w(TAG, "Could not backfill PSN Account ID from token info: " + e.getMessage());
            }
        }
        return active;
    }

    /**
     * Return a valid access token, refreshing silently if needed (may block on network).
     * Preserved for callers such as {@code RemotePlayInternetActivity}.
     */
    @Nullable
    public synchronized String getAccessToken()
    {
        PsnTokens tokens = getValidTokens();
        return tokens != null ? tokens.accessToken : null;
    }

    /**
     * Asynchronously obtain valid tokens, refreshing if needed, then deliver on
     * the main thread. Calls {@code onPsnError("refresh_required")} when full re-login is needed.
     */
    public void getValidTokensAsync(final PsnAuthListener listener)
    {
        new Thread(() ->
        {
            try
            {
                final PsnTokens tokens = getValidTokens();
                postMain(() ->
                {
                    if (tokens != null)
                    {
                        listener.onPsnAuthenticated(tokens);
                    }
                    else
                    {
                        listener.onPsnError("refresh_required");
                    }
                });
            }
            catch (Exception e)
            {
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                postMain(() -> listener.onPsnError(msg));
            }
        }, "PsnTokenRefresh").start();
    }

    /**
     * Exchange an authorization code for PSN access/refresh tokens, look up the user's
     * PSN Account ID via {@code GET TOKEN_URL/<access_token>}, persist all credentials,
     * and deliver the result on the main thread.
     */
    public void exchangeCodeForTokens(final String code, final PsnAuthListener listener)
    {
        new Thread(() ->
        {
            try
            {
                PsnTokens tokens = exchangeCodeForTokensBlocking(code);
                AccountInfo info = fetchAccountInfoBlocking(tokens.accessToken);
                final PsnTokens complete = tokens.withAccountInfo(
                        info.userId, info.onlineId, info.accountIdBase64);
                synchronized (PsnTokenProvider.this)
                {
                    saveTokens(complete);
                    getOrCreateClientDuid();
                    prefs.edit().putBoolean(KEY_TOKEN_HAS_DUID, true).apply();
                }
                postMain(() -> listener.onPsnAuthenticated(complete));
            }
            catch (Exception e)
            {
                LimeLog.e(TAG, "PSN code exchange failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                postMain(() -> listener.onPsnError(msg));
            }
        }, "PsnCodeExchange").start();
    }

    /**
     * Fetches PlayStation consoles associated with the signed-in PSN account via Sony's
     * {@code cloudAssistedNavigation} API and delivers the list on the main thread.
     */
    public void fetchPsnConsolesAsync(final PsnConsolesListener listener)
    {
        new Thread(() ->
        {
            try
            {
                PsnTokens tokens = getValidTokens();
                if (tokens == null || tokens.accessToken == null || tokens.accessToken.isEmpty())
                {
                    postMain(() -> listener.onPsnConsolesError("refresh_required"));
                    return;
                }
                final List<PsnConsoleDevice> consoles = fetchPsnConsolesBlocking(tokens.accessToken);
                postMain(() -> listener.onPsnConsolesLoaded(consoles));
            }
            catch (Exception e)
            {
                LimeLog.e(TAG, "PSN cloud console discovery failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                postMain(() -> listener.onPsnConsolesError(msg));
            }
        }, "PsnCloudConsoles").start();
    }

    /**
     * Clears stored PSN OAuth tokens and account identity fields while preserving the
     * generated client DUID.
     */
    public synchronized void clearTokens()
    {
        prefs.edit()
                .remove(KEY_ACCESS_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .remove(KEY_TOKEN_TYPE)
                .remove(KEY_EXPIRES_AT_MS)
                .remove(KEY_REFRESH_EXPIRES_AT_MS)
                .remove(KEY_SCOPE)
                .remove(KEY_ID_TOKEN)
                .remove(KEY_OAUTH_CLIENT_ID)
                .remove(KEY_PSN_USER_ID)
                .remove(KEY_PSN_ONLINE_ID)
                .remove(KEY_PSN_ACCOUNT_ID_B64)
                .remove(KEY_TOKEN_HAS_DUID)
                .remove("npsso")
                .apply();
    }

    /* ------------------------------------------------------------------ */
    /* Internal HTTP operations                                           */
    /* ------------------------------------------------------------------ */

    private PsnTokens exchangeCodeForTokensBlocking(String code) throws IOException, JSONException
    {
        if (code == null || code.trim().isEmpty())
        {
            throw new IOException("Authorization code is empty");
        }

        FormBody body = new FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code.trim())
                .add("redirect_uri", REDIRECT_URI)
                .add("scope", SCOPE)
                .build();

        Request request = new Request.Builder()
                .url(TOKEN_URL)
                .post(body)
                .header("Authorization", Credentials.basic(CLIENT_ID, CLIENT_SECRET))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "remoteplay Windows")
                .build();

        String responseBody;
        try (Response response = http.newCall(request).execute())
        {
            String raw = response.body() != null ? response.body().string() : "{}";
            if (!response.isSuccessful())
            {
                throw new IOException("Token exchange failed (HTTP " + response.code() + "): "
                        + summarizeOAuthError(raw));
            }
            responseBody = raw;
        }

        return parseTokenJson(responseBody, null);
    }

    private PsnTokens refreshTokensBlocking(String refreshToken) throws IOException, JSONException
    {
        FormBody body = new FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("redirect_uri", REDIRECT_URI)
                .add("scope", SCOPE)
                .build();

        Request request = new Request.Builder()
                .url(TOKEN_URL)
                .post(body)
                .header("Authorization", Credentials.basic(CLIENT_ID, CLIENT_SECRET))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "remoteplay Windows")
                .build();

        String responseBody;
        try (Response response = http.newCall(request).execute())
        {
            String raw = response.body() != null ? response.body().string() : "{}";
            if (!response.isSuccessful())
            {
                throw new IOException("Token refresh failed (HTTP " + response.code() + "): "
                        + summarizeOAuthError(raw));
            }
            responseBody = raw;
        }

        return parseTokenJson(responseBody, refreshToken);
    }

    private AccountInfo fetchAccountInfoBlocking(String accessToken) throws IOException, JSONException
    {
        String infoUrl = TOKEN_URL + "/" + urlEncode(accessToken);
        Request request = new Request.Builder()
                .url(infoUrl)
                .get()
                .header("Authorization", Credentials.basic(CLIENT_ID, CLIENT_SECRET))
                .header("Accept", "application/json")
                .header("User-Agent", "remoteplay Windows")
                .build();

        String responseBody;
        try (Response response = http.newCall(request).execute())
        {
            String raw = response.body() != null ? response.body().string() : "{}";
            if (!response.isSuccessful())
            {
                throw new IOException("PSN account lookup failed (HTTP " + response.code() + "): "
                        + summarizeOAuthError(raw));
            }
            responseBody = raw;
        }

        JSONObject json = new JSONObject(responseBody);
        String userId = nonEmptyOrNull(json.optString("user_id", null));
        if (userId == null)
        {
            throw new IOException("PSN account lookup response missing user_id");
        }
        String onlineId = nonEmptyOrNull(json.optString("online_id", null));
        if (onlineId == null)
        {
            onlineId = nonEmptyOrNull(json.optString("onlineId", null));
        }
        String accountIdB64 = encodeAccountIdBase64(userId);
        return new AccountInfo(userId, onlineId, accountIdB64);
    }

    private List<PsnConsoleDevice> fetchPsnConsolesBlocking(String accessToken) throws IOException
    {
        Request request = new Request.Builder()
                .url(CLOUD_CLIENTS_URL)
                .get()
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept-Language", "jp")
                .header("Accept", "application/json")
                .build();

        try (Response response = http.newCall(request).execute())
        {
            String raw = response.body() != null ? response.body().string() : "{}";
            if (!response.isSuccessful())
            {
                throw new IOException("PSN console discovery failed (HTTP " + response.code() + "): "
                        + summarizeOAuthError(raw));
            }
            return parseCloudClientsJson(raw);
        }
    }

    private static PsnTokens parseTokenJson(String responseBody, @Nullable String fallbackRefreshToken)
            throws IOException, JSONException
    {
        JSONObject json = new JSONObject(responseBody);
        String accessToken = nonEmptyOrNull(json.optString("access_token", null));
        if (accessToken == null)
        {
            throw new IOException("No access_token in token response");
        }
        String refreshToken = nonEmptyOrNull(json.optString("refresh_token", null));
        if (refreshToken == null)
        {
            refreshToken = fallbackRefreshToken;
        }
        String tokenType = json.optString("token_type", "Bearer");
        long expiresIn = json.optLong("expires_in", 0L);
        long refreshExpiresIn = json.optLong("refresh_token_expires_in", 0L);
        String scope = json.optString("scope", SCOPE);
        String idToken = nonEmptyOrNull(json.optString("id_token", null));

        return new PsnTokens(accessToken, refreshToken, tokenType,
                expiresIn, refreshExpiresIn, scope, idToken);
    }

    /**
     * Extracts a compact, non-secret error description from Sony's OAuth JSON error bodies.
     */
    private static String summarizeOAuthError(String rawBody)
    {
        if (rawBody == null || rawBody.trim().isEmpty())
        {
            return "empty response";
        }
        try
        {
            JSONObject obj = new JSONObject(rawBody);
            String desc = nonEmptyOrNull(obj.optString("error_description", null));
            String err = nonEmptyOrNull(obj.optString("error", null));
            String code = nonEmptyOrNull(obj.optString("error_code", null));
            StringBuilder sb = new StringBuilder();
            if (err != null) sb.append(err);
            if (code != null)
            {
                if (sb.length() > 0) sb.append(" ");
                sb.append("(").append(code).append(")");
            }
            if (desc != null)
            {
                if (sb.length() > 0) sb.append(": ");
                sb.append(desc);
            }
            if (sb.length() > 0)
            {
                return sb.toString();
            }
        }
        catch (JSONException ignored)
        {
        }
        String trimmed = rawBody.trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 160) + "..." : trimmed;
    }

    /* ------------------------------------------------------------------ */
    /* Persistence                                                        */
    /* ------------------------------------------------------------------ */

    private boolean isStoredClientCurrent()
    {
        String storedClientId = prefs.getString(KEY_OAUTH_CLIENT_ID, null);
        return CLIENT_ID.equals(storedClientId);
    }

    private void saveTokens(PsnTokens tokens)
    {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString(KEY_OAUTH_CLIENT_ID, CLIENT_ID);
        editor.putString(KEY_ACCESS_TOKEN, tokens.accessToken);
        if (tokens.refreshToken != null && !tokens.refreshToken.isEmpty())
        {
            editor.putString(KEY_REFRESH_TOKEN, tokens.refreshToken);
        }
        editor.putString(KEY_TOKEN_TYPE, tokens.tokenType);
        editor.putLong(KEY_EXPIRES_AT_MS, tokens.expiresAtMs);
        editor.putLong(KEY_REFRESH_EXPIRES_AT_MS, tokens.refreshExpiresAtMs);
        editor.putString(KEY_SCOPE, tokens.scope);
        if (tokens.idToken != null && !tokens.idToken.isEmpty())
        {
            editor.putString(KEY_ID_TOKEN, tokens.idToken);
        }
        if (tokens.userId != null && !tokens.userId.isEmpty())
        {
            editor.putString(KEY_PSN_USER_ID, tokens.userId);
        }
        if (tokens.onlineId != null && !tokens.onlineId.isEmpty())
        {
            editor.putString(KEY_PSN_ONLINE_ID, tokens.onlineId);
        }
        if (tokens.accountIdBase64 != null && !tokens.accountIdBase64.isEmpty())
        {
            editor.putString(KEY_PSN_ACCOUNT_ID_B64, tokens.accountIdBase64);
        }
        editor.apply();
    }

    @Nullable
    private PsnTokens loadTokens()
    {
        if (!isStoredClientCurrent())
        {
            return null;
        }
        String accessToken = nonEmptyOrNull(prefs.getString(KEY_ACCESS_TOKEN, null));
        if (accessToken == null)
        {
            return null;
        }
        return PsnTokens.fromStored(
                accessToken,
                nonEmptyOrNull(prefs.getString(KEY_REFRESH_TOKEN, null)),
                prefs.getString(KEY_TOKEN_TYPE, "Bearer"),
                prefs.getLong(KEY_EXPIRES_AT_MS, 0L),
                prefs.getLong(KEY_REFRESH_EXPIRES_AT_MS, 0L),
                prefs.getString(KEY_SCOPE, SCOPE),
                nonEmptyOrNull(prefs.getString(KEY_ID_TOKEN, null)),
                nonEmptyOrNull(prefs.getString(KEY_PSN_USER_ID, null)),
                nonEmptyOrNull(prefs.getString(KEY_PSN_ONLINE_ID, null)),
                nonEmptyOrNull(prefs.getString(KEY_PSN_ACCOUNT_ID_B64, null))
        );
    }

    /* ------------------------------------------------------------------ */
    /* Utility helpers                                                    */
    /* ------------------------------------------------------------------ */

    private void postMain(Runnable runnable)
    {
        if (Looper.myLooper() == Looper.getMainLooper())
        {
            runnable.run();
        }
        else
        {
            main.post(runnable);
        }
    }

    @Nullable
    private static String nonEmptyOrNull(@Nullable String s)
    {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String bytesToLowerHex(byte[] bytes)
    {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++)
        {
            int v = bytes[i] & 0xFF;
            chars[i * 2] = HEX_LOWER[v >>> 4];
            chars[i * 2 + 1] = HEX_LOWER[v & 0x0F];
        }
        return new String(chars);
    }

    private static boolean isLowercaseHex(String s)
    {
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            boolean valid = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!valid)
            {
                return false;
            }
        }
        return true;
    }
}
