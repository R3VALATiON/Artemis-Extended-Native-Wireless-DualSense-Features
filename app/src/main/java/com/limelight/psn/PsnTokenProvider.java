package com.limelight.psn;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.limelight.LimeLog;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Credentials;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * PSN OAuth2 token provider for Local and Internet Remote Play.
 *
 * Flow:
 *   1. User signs in to Sony PSN via the system browser (or WebView) at
 *      https://ca.account.sony.com/api/authz/v3/oauth/authorize with
 *      redirect_uri=com.scee.psxandroid.scecompcall://redirect
 *      (or signs in to get the NPSSO cookie at https://ca.account.sony.com/api/v1/ssocookie).
 *   2. Authorization code (?code=...) is captured via deep link or manual redirect URL paste
 *      (or exchanged from NPSSO via GET /authorize with Cookie: npsso=<NPSSO> and no auto-redirect).
 *   3. Exchange code for tokens:
 *      POST /token with Basic auth (client_id:client_secret),
 *      grant_type=authorization_code, redirect_uri=com.scee.psxandroid.scecompcall://redirect,
 *      token_format=jwt
 *   4. Reuse on subsequent launches: use access_token while valid; otherwise
 *      silently refresh via grant_type=refresh_token; only fall back to full
 *      login when the refresh token is expired/revoked.
 *
 * Tokens are persisted in AndroidX EncryptedSharedPreferences on API 23+ (with safe
 * fallback to MODE_PRIVATE SharedPreferences on API 21–22 or broken/headless Keystores).
 */
public class PsnTokenProvider
{
    private static final String TAG = "PsnTokenProvider";

    // Sony PSN OAuth2 endpoints (psn-api@2.18.1 / official PS Remote Play app).
    public static final String AUTHORIZE_URL =
            "https://ca.account.sony.com/api/authz/v3/oauth/authorize";
    public static final String TOKEN_URL =
            "https://ca.account.sony.com/api/authz/v3/oauth/token";
    public static final String SSO_COOKIE_URL =
            "https://ca.account.sony.com/api/v1/ssocookie";

    // Official PS Remote Play / psxandroid client credentials.
    // NOTE: Sony strictly validates redirect_uri against this client_id — only
    // com.scee.psxandroid.scecompcall://redirect is accepted.
    public static final String CLIENT_ID = "09515159-7237-4370-9b40-3806e67c0891";
    private static final String CLIENT_SECRET = "ucPjka5tntB2KqsP";
    public static final String REDIRECT_URI = "com.scee.psxandroid.scecompcall://redirect";
    public static final String SCOPE = "psn:mobile.v2.core psn:clientapp";

    // Shared preferences store (shared with RemotePlayLocalActivity & RemotePlayPsnProvider).
    public static final String PREFS_NAME = "artemis_psn_tokens";
    public static final String KEY_ACCESS_TOKEN = "access_token";
    public static final String KEY_REFRESH_TOKEN = "refresh_token";
    public static final String KEY_TOKEN_TYPE = "token_type";
    public static final String KEY_EXPIRES_AT_MS = "expires_at_ms";
    public static final String KEY_REFRESH_EXPIRES_AT_MS = "refresh_expires_at_ms";
    public static final String KEY_SCOPE = "scope";
    public static final String KEY_ID_TOKEN = "id_token";
    public static final String KEY_NPSSO = "npsso";

    // Small skew so we refresh before the token actually expires.
    private static final long REFRESH_LEAD_MS = TimeUnit.MINUTES.toMillis(2);

    private final Context context;
    private final OkHttpClient http;
    private final OkHttpClient noRedirectHttp;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Nullable
    private LoginActivityCallback loginCallback;
    @Nullable
    private OnPsnCodeListener psnCodeListener;

    public interface PsnAuthListener
    {
        void onPsnAuthenticated(PsnTokens tokens);
        void onPsnError(String error);
    }

    /** Activity host that exposes its WebView for the NPSSO sign-in step. */
    public interface LoginActivityCallback
    {
        WebView getPsnWebView();
        void showPsnWebView(boolean show);
    }

    /** Fired when the WebView captures the ?code= from the OAuth redirect. */
    public interface OnPsnCodeListener
    {
        void onPsnCode(String code);
    }

    public static class PsnTokens
    {
        public final String accessToken;
        public final String refreshToken;
        public final String tokenType;
        public final long expiresAtMs;
        public final long refreshExpiresAtMs;
        public final String scope;
        public final String idToken;

        public PsnTokens(String accessToken, String refreshToken, String tokenType,
                         long expiresInSec, long refreshExpiresInSec, String scope, String idToken)
        {
            this(accessToken, refreshToken, tokenType,
                    System.currentTimeMillis() + (expiresInSec > 0 ? expiresInSec : 0L) * 1000L,
                    System.currentTimeMillis() + (refreshExpiresInSec > 0 ? refreshExpiresInSec : 0L) * 1000L,
                    scope, idToken, true);
        }

        private PsnTokens(String accessToken, String refreshToken, String tokenType,
                          long expiresAtMs, long refreshExpiresAtMs, String scope, String idToken,
                          boolean absoluteTimestamps)
        {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.tokenType = tokenType;
            this.expiresAtMs = expiresAtMs;
            this.refreshExpiresAtMs = refreshExpiresAtMs;
            this.scope = scope;
            this.idToken = idToken;
        }

        static PsnTokens fromStored(String accessToken, String refreshToken, String tokenType,
                                    long expiresAtMs, long refreshExpiresAtMs,
                                    String scope, String idToken)
        {
            return new PsnTokens(accessToken, refreshToken, tokenType,
                    expiresAtMs, refreshExpiresAtMs, scope, idToken, true);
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
     * Builds the canonical PSN OAuth2 authorize URL for system browser / WebView sign-in.
     * Uses Sony's exact registered redirect_uri ({@link #REDIRECT_URI}).
     */
    public static String buildBrowserAuthorizeUrl()
    {
        try
        {
            return AUTHORIZE_URL + "?" +
                    "access_type=offline" +
                    "&client_id=" + CLIENT_ID +
                    "&redirect_uri=" + URLEncoder.encode(REDIRECT_URI, "UTF-8") +
                    "&response_type=code" +
                    "&scope=" + URLEncoder.encode(SCOPE, "UTF-8");
        }
        catch (UnsupportedEncodingException e)
        {
            // UTF-8 is always supported on Android.
            throw new IllegalStateException(e);
        }
    }

    /**
     * Extracts an OAuth2 authorization code from either a full redirect URL
     * (e.g. {@code com.scee.psxandroid.scecompcall://redirect?code=v3.xxx&cid=...})
     * or a raw pasted authorization code string.
     */
    @Nullable
    public static String extractCodeFromInput(@Nullable String input)
    {
        if (input == null) return null;
        String trimmed = input.trim();
        if (trimmed.isEmpty()) return null;

        if (trimmed.contains("://") || trimmed.contains("?"))
        {
            try
            {
                Uri uri = Uri.parse(trimmed);
                String code = uri.getQueryParameter("code");
                if (code != null && !code.trim().isEmpty())
                {
                    return code.trim();
                }
            }
            catch (Exception ignored)
            {
            }
        }

        // Accept a raw code token if the user pasted just the code value (no spaces/URL chars).
        if (!trimmed.contains(" ") && !trimmed.contains("://") && !trimmed.contains("&"))
        {
            return trimmed;
        }
        return null;
    }

    public PsnTokenProvider(Context context)
    {
        this.context = context.getApplicationContext();
        this.prefs = openPrefsSafely(this.context);
        this.http = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build();
        this.noRedirectHttp = this.http.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    public void setLoginCallback(@Nullable LoginActivityCallback callback)
    {
        this.loginCallback = callback;
    }

    public void setPsnCodeListener(@Nullable OnPsnCodeListener listener)
    {
        this.psnCodeListener = listener;
    }

    /**
     * Returns the currently cached access token WITHOUT performing network I/O.
     * Safe to call on the main thread for quick status checks.
     */
    @Nullable
    public synchronized String getCachedAccessToken()
    {
        PsnTokens tokens = loadTokens();
        if (tokens != null && tokens.accessToken != null && !tokens.accessToken.isEmpty())
        {
            return tokens.accessToken;
        }
        return null;
    }

    /**
     * Returns true if a non-expired access token or usable refresh token is stored locally.
     * Safe to call on the main thread.
     */
    public synchronized boolean hasStoredCredentials()
    {
        PsnTokens tokens = loadTokens();
        return tokens != null && (tokens.accessTokenValid() || tokens.refreshTokenUsable());
    }

    /**
     * Returns a currently-valid access token, silently refreshing if needed.
     * May perform blocking network I/O — call from a background thread.
     * If no usable refresh token exists, returns null and the caller must start
     * the full PSN login flow.
     */
    @Nullable
    public synchronized PsnTokens getValidTokens()
    {
        PsnTokens tokens = loadTokens();
        if (tokens == null)
        {
            return null;
        }
        if (tokens.accessTokenValid())
        {
            return tokens;
        }
        if (tokens.refreshTokenUsable())
        {
            try
            {
                PsnTokens refreshed = refreshTokensBlocking(tokens.refreshToken);
                saveTokens(refreshed);
                return refreshed;
            }
            catch (IOException | JSONException e)
            {
                LimeLog.e(TAG, "Silent refresh failed", e);
                return null;
            }
        }
        return null;
    }

    /**
     * Asynchronously obtain valid tokens, refreshing if needed, then deliver on
     * the main thread. Calls onPsnError("refresh_required") when full re-login is needed.
     */
    public void getValidTokensAsync(final PsnAuthListener listener)
    {
        new Thread(() ->
        {
            try
            {
                final PsnTokens tokens = getValidTokens();
                main.post(() ->
                {
                    if (tokens != null)
                        listener.onPsnAuthenticated(tokens);
                    else
                        listener.onPsnError("refresh_required");
                });
            }
            catch (Exception e)
            {
                main.post(() -> listener.onPsnError(e.toString()));
            }
        }, "PsnTokenRefresh").start();
    }

    /**
     * Exchange an authorization code for PSN access/refresh tokens, then deliver
     * result on the main thread via the listener.
     */
    public void exchangeCodeForTokens(final String code, final PsnAuthListener listener)
    {
        new Thread(() ->
        {
            try
            {
                final PsnTokens tokens = exchangeCodeForTokensBlocking(code);
                saveTokens(tokens);
                main.post(() -> listener.onPsnAuthenticated(tokens));
            }
            catch (Exception e)
            {
                LimeLog.e(TAG, "Code exchange failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                main.post(() -> listener.onPsnError(msg));
            }
        }, "PsnCodeExchange").start();
    }

    /**
     * Return a valid access token, refreshing silently if needed (may block on network).
     * Call from a background thread; use {@link #getCachedAccessToken()} on the UI thread.
     */
    @Nullable
    public synchronized String getAccessToken()
    {
        PsnTokens tokens = getValidTokens();
        return tokens != null ? tokens.accessToken : null;
    }

    /**
     * Start the embedded WebView PSN sign-in flow (NPSSO capture).
     */
    public void startPsnLogin(Activity activity)
    {
        if (loginCallback == null)
        {
            throw new IllegalStateException("LoginActivityCallback not set");
        }
        WebView webView = loginCallback.getPsnWebView();
        if (webView == null)
        {
            throw new IllegalStateException("No PSN WebView available");
        }
        webView.setWebViewClient(new PsnWebViewClient(psnCodeListener));
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        loginCallback.showPsnWebView(true);
        webView.loadUrl(SSO_COOKIE_URL);
    }

    /** Capture NPSSO from the WebView cookie store after the user signs in. */
    @Nullable
    public static String extractNpsso(WebView webView)
    {
        if (webView == null)
        {
            return null;
        }
        String cookies = CookieSyncHelper.getCookies(webView.getContext(), SSO_COOKIE_URL);
        if (cookies == null)
        {
            return null;
        }
        for (String part : cookies.split(";"))
        {
            part = part.trim();
            if (part.startsWith("npsso="))
            {
                return part.substring("npsso=".length());
            }
        }
        return null;
    }

    /**
     * Exchange an NPSSO cookie for an authorization code, then exchange the code
     * for access/refresh tokens. Delivers result on the main thread.
     */
    public void exchangeNpsso(final String npsso, final PsnAuthListener listener)
    {
        new Thread(() ->
        {
            try
            {
                String code = authorizeGetCode(npsso);
                PsnTokens tokens = exchangeCodeForTokensBlocking(code);
                saveTokens(tokens);
                prefs.edit().putString(KEY_NPSSO, npsso).apply();
                main.post(() -> listener.onPsnAuthenticated(tokens));
            }
            catch (Exception e)
            {
                LimeLog.e(TAG, "NPSSO exchange failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                main.post(() -> listener.onPsnError(msg));
            }
        }, "PsnNpssoExchange").start();
    }

    /* ------------------------------------------------------------------ */
    /* Internal: authorize (NPSSO -> code)                                */
    /* ------------------------------------------------------------------ */

    private String authorizeGetCode(String npsso) throws IOException
    {
        Uri uri = Uri.parse(AUTHORIZE_URL).buildUpon()
                .appendQueryParameter("access_type", "offline")
                .appendQueryParameter("client_id", CLIENT_ID)
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPE)
                .build();

        Request request = new Request.Builder()
                .url(uri.toString())
                .header("Cookie", "npsso=" + npsso)
                .header("User-Agent", "remoteplay Windows")
                .build();

        try (Response response = noRedirectHttp.newCall(request).execute())
        {
            String location = response.header("Location");
            if (location == null)
            {
                throw new IOException("No redirect location from authorize endpoint (HTTP "
                        + response.code() + ")");
            }

            Uri redirect = Uri.parse(location);
            String code = redirect.getQueryParameter("code");
            if (code == null || code.isEmpty())
            {
                String err = redirect.getQueryParameter("error_description");
                if (err == null) err = redirect.getQueryParameter("error");
                throw new IOException("Authorization code not present in redirect"
                        + (err != null ? " (" + err + ")" : ""));
            }
            return code;
        }
    }

    /* ------------------------------------------------------------------ */
    /* Internal: code -> tokens                                           */
    /* ------------------------------------------------------------------ */

    private PsnTokens exchangeCodeForTokensBlocking(String code) throws IOException, JSONException
    {
        FormBody body = new FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", REDIRECT_URI)
                .add("token_format", "jwt")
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
                throw new IOException("Token HTTP " + response.code() + ": " + raw);
            }
            responseBody = raw;
        }

        JSONObject json = new JSONObject(responseBody);
        String accessToken = json.optString("access_token", null);
        String refreshToken = json.optString("refresh_token", null);
        String tokenType = json.optString("token_type", "Bearer");
        long expiresIn = json.optLong("expires_in", 0);
        long refreshExpiresIn = json.optLong("refresh_token_expires_in", 0);
        String scope = json.optString("scope", SCOPE);
        String idToken = json.optString("id_token", null);

        if (accessToken == null || accessToken.isEmpty())
        {
            throw new IOException("No access_token in token response");
        }

        return new PsnTokens(accessToken, refreshToken, tokenType, expiresIn,
                refreshExpiresIn, scope, idToken);
    }

    /* ------------------------------------------------------------------ */
    /* Internal: refresh (refresh_token -> new access_token)              */
    /* ------------------------------------------------------------------ */

    private PsnTokens refreshTokensBlocking(String refreshToken) throws IOException, JSONException
    {
        FormBody body = new FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("token_format", "jwt")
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
                throw new IOException("Refresh HTTP " + response.code() + ": " + raw);
            }
            responseBody = raw;
        }

        JSONObject json = new JSONObject(responseBody);
        String accessToken = json.optString("access_token", null);
        String newRefreshToken = json.optString("refresh_token", refreshToken);
        String tokenType = json.optString("token_type", "Bearer");
        long expiresIn = json.optLong("expires_in", 0);
        long refreshExpiresIn = json.optLong("refresh_token_expires_in", 0);
        String scope = json.optString("scope", SCOPE);
        String idToken = json.optString("id_token", null);

        if (accessToken == null || accessToken.isEmpty())
        {
            throw new IOException("No access_token in refresh response");
        }

        return new PsnTokens(accessToken, newRefreshToken, tokenType, expiresIn,
                refreshExpiresIn, scope, idToken);
    }

    /* ------------------------------------------------------------------ */
    /* Persistence                                                        */
    /* ------------------------------------------------------------------ */

    private void saveTokens(PsnTokens tokens)
    {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString(KEY_ACCESS_TOKEN, tokens.accessToken);
        if (tokens.refreshToken != null)
            editor.putString(KEY_REFRESH_TOKEN, tokens.refreshToken);
        editor.putString(KEY_TOKEN_TYPE, tokens.tokenType);
        editor.putLong(KEY_EXPIRES_AT_MS, tokens.expiresAtMs);
        editor.putLong(KEY_REFRESH_EXPIRES_AT_MS, tokens.refreshExpiresAtMs);
        editor.putString(KEY_SCOPE, tokens.scope);
        if (tokens.idToken != null)
            editor.putString(KEY_ID_TOKEN, tokens.idToken);
        editor.apply();
    }

    @Nullable
    private PsnTokens loadTokens()
    {
        String accessToken = prefs.getString(KEY_ACCESS_TOKEN, null);
        if (accessToken == null || accessToken.isEmpty())
        {
            return null;
        }
        long expiresAtMs = prefs.getLong(KEY_EXPIRES_AT_MS, 0L);
        long refreshExpiresAtMs = prefs.getLong(KEY_REFRESH_EXPIRES_AT_MS, 0L);
        return PsnTokens.fromStored(
                accessToken,
                prefs.getString(KEY_REFRESH_TOKEN, null),
                prefs.getString(KEY_TOKEN_TYPE, "Bearer"),
                expiresAtMs,
                refreshExpiresAtMs,
                prefs.getString(KEY_SCOPE, SCOPE),
                prefs.getString(KEY_ID_TOKEN, null)
        );
    }

    /** Clear all persisted PSN tokens (logout / revoked refresh token). */
    public void clearTokens()
    {
        prefs.edit().clear().apply();
    }
}

/**
 * Reads cookies for a given URL from the Android WebView CookieManager.
 */
class CookieSyncHelper
{
    @Nullable
    static String getCookies(Context context, String url)
    {
        try
        {
            android.webkit.CookieManager cookieManager = android.webkit.CookieManager.getInstance();
            if (cookieManager == null)
            {
                return null;
            }
            return cookieManager.getCookie(url);
        }
        catch (Exception e)
        {
            return null;
        }
    }
}

/**
 * WebViewClient that intercepts the OAuth redirect to the custom-scheme
 * redirect_uri and reports the ?code= parameter via the listener.
 */
class PsnWebViewClient extends WebViewClient
{
    private final PsnTokenProvider.OnPsnCodeListener listener;

    PsnWebViewClient(@Nullable PsnTokenProvider.OnPsnCodeListener listener)
    {
        this.listener = listener;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url)
    {
        Uri uri = Uri.parse(url);
        String schemeAuthority = uri.getScheme() + "://" + uri.getAuthority();
        if (PsnTokenProvider.REDIRECT_URI.equals(schemeAuthority))
        {
            String code = uri.getQueryParameter("code");
            if (code != null && listener != null)
            {
                listener.onPsnCode(code);
                return true;
            }
        }
        return false;
    }
}
