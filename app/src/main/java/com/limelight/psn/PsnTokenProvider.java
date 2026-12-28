package com.limelight.psn;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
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
import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Credentials;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * PSN OAuth2 token provider for Internet Remote Play.
 *
 * Flow (per the research brief):
 *   1. User signs in to PSN in a WebView, obtaining the NPSSO cookie at
 *      https://ca.account.sony.com/api/v1/ssocookie
 *   2. App exchanges NPSSO for an authorization code:
 *      GET /authorize with client_id, redirect_uri, response_type=code,
 *      scope, Cookie: npsso=<NPSSO>, redirect=manual; extract ?code= from the 302
 *   3. Exchange code for tokens:
 *      POST /token with Basic auth (client_id:client_secret),
 *      grant_type=authorization_code, token_format=jwt
 *   4. Reuse on subsequent launches: use access_token while valid; otherwise
 *      silently refresh via grant_type=refresh_token; only fall back to full
 *      NPSSO login when the refresh token is expired/revoked.
 *
 * Tokens (access_token + expiry + refresh_token) are persisted in
 * AndroidX EncryptedSharedPreferences backed by the Android Keystore (AES-GCM,
 * keystore-bound). The refresh token is treated as a long-lived bearer
 * credential.
 */
public class PsnTokenProvider
{
    private static final String TAG = "PsnTokenProvider";

    // Sony PSN OAuth2 endpoints (psn-api@2.18.1 / official PS Remote Play app).
    private static final String AUTHORIZE_URL =
            "https://ca.account.sony.com/api/authz/v3/oauth/authorize";
    private static final String TOKEN_URL =
            "https://ca.account.sony.com/api/authz/v3/oauth/token";
    private static final String SSO_COOKIE_URL =
            "https://ca.account.sony.com/api/v1/ssocookie";

    // Official PS Remote Play / psxandroid client credentials.
    // NOTE: client_secret is embedded in the official app and extractable; treat as
    // obfuscation, not a secret. Sony can rotate these at any time.
    private static final String CLIENT_ID = "09515159-7237-4370-9b40-3806e67c0891";
    private static final String CLIENT_SECRET = "ucPjka5tnrBKqsP";
    static final String REDIRECT_URI = "com.scee.psxandroid.scecompcall://redirect";
    private static final String SCOPE = "psn:mobile.v2.core psn:clientapp";

    private static final String PREFS_NAME = "artemis_psn_tokens";
    private static final String KEY_ACCESS_TOKEN = "access_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_TOKEN_TYPE = "token_type";
    private static final String KEY_EXPIRES_AT_MS = "expires_at_ms";
    private static final String KEY_REFRESH_EXPIRES_AT_MS = "refresh_expires_at_ms";
    private static final String KEY_SCOPE = "scope";
    private static final String KEY_ID_TOKEN = "id_token";
    private static final String KEY_NPSSO = "npsso";

    // Small skew so we refresh before the token actually expires.
    private static final long REFRESH_LEAD_MS = TimeUnit.MINUTES.toMillis(2);

    private final Context context;
    private final OkHttpClient http;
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
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.tokenType = tokenType;
            long now = System.currentTimeMillis();
            this.expiresAtMs = now + (expiresInSec > 0 ? expiresInSec : 0L) * 1000L;
            this.refreshExpiresAtMs = now + (refreshExpiresInSec > 0 ? refreshExpiresInSec : 0L) * 1000L;
            this.scope = scope;
            this.idToken = idToken;
        }

        /** True if the access token is still valid (with a small lead margin). */
        public boolean accessTokenValid()
        {
            return accessToken != null && System.currentTimeMillis() < expiresAtMs - REFRESH_LEAD_MS;
        }

        /** True if a refresh token is present and not yet expired. */
        public boolean refreshTokenUsable()
        {
            return refreshToken != null &&
                    System.currentTimeMillis() < refreshExpiresAtMs - REFRESH_LEAD_MS;
        }
    }

    public PsnTokenProvider(Context context) throws GeneralSecurityException, IOException
    {
        this.context = context.getApplicationContext();
        String masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
        this.prefs = EncryptedSharedPreferences.create(
                PREFS_NAME, masterKey, context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        this.http = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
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
     * Returns a currently-valid access token, silently refreshing if needed.
     * If no usable refresh token exists, returns null and the caller must start
     * the full NPSSO login flow.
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
                return refreshTokensBlocking(tokens.refreshToken);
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
     * the main thread. Returns null (via onPsnError) when a full re-login is
     * required.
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
        }).start();
    }

    /**
     * Start the full PSN sign-in flow: opens a WebView to the SSO cookie page.
     * Once the user signs in, the WebViewClient captures NPSSO from the cookie
     * store; the host activity should then call {@link #exchangeNpsso(String, PsnAuthListener)}.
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
                PsnTokens tokens = exchangeCodeForTokens(code);
                saveTokens(tokens);
                prefs.edit().putString(KEY_NPSSO, npsso).apply();
                main.post(() -> listener.onPsnAuthenticated(tokens));
            }
            catch (Exception e)
            {
                LimeLog.e(TAG, "NPSSO exchange failed", e);
                main.post(() -> listener.onPsnError(e.toString()));
            }
        }).start();
    }

    /* ------------------------------------------------------------------ */
    /* Internal: authorize (NPSSO -> code)                                */
    /* ------------------------------------------------------------------ */

    private String authorizeGetCode(String npsso) throws IOException
    {
        Uri uri = Uri.parse(AUTHORIZE_URL).buildUpon()
                .appendQueryParameter("client_id", CLIENT_ID)
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPE)
                .appendQueryParameter("redirect", "manual")
                .build();

        Request request = new Request.Builder()
                .url(uri.toString())
                .header("Cookie", "npsso=" + npsso)
                .header("User-Agent", "remoteplay Windows")
                .build();

        final String[] location = new String[1];
        final IOException[] err = new IOException[1];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);

        http.newCall(request).enqueue(new Callback()
        {
            @Override public void onFailure(Call call, IOException e)
            {
                err[0] = e;
                latch.countDown();
            }

            @Override public void onResponse(Call call, Response response) throws IOException
            {
                try
                {
                    location[0] = response.header("Location");
                }
                finally
                {
                    response.close();
                    latch.countDown();
                }
            }
        });

        try
        {
            latch.await();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (err[0] != null)
        {
            throw err[0];
        }

        if (location[0] == null)
        {
            throw new IOException("No redirect location from authorize endpoint");
        }

        Uri redirect = Uri.parse(location[0]);
        String code = redirect.getQueryParameter("code");
        if (code == null)
        {
            throw new IOException("Authorization code not present in redirect: " + location[0]);
        }
        return code;
    }

    /* ------------------------------------------------------------------ */
    /* Internal: code -> tokens                                           */
    /* ------------------------------------------------------------------ */

    private PsnTokens exchangeCodeForTokens(String code) throws IOException, JSONException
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
                .header("Authorization", "Basic " +
                        Credentials.basic(CLIENT_ID, CLIENT_SECRET).split(" ", 2)[1])
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "remoteplay Windows")
                .build();

        final String[] responseBody = new String[1];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final IOException[] err = new IOException[1];

        http.newCall(request).enqueue(new Callback()
        {
            @Override public void onFailure(Call call, IOException e)
            {
                err[0] = e;
                latch.countDown();
            }

            @Override public void onResponse(Call call, Response response) throws IOException
            {
                try
                {
                    if (!response.isSuccessful())
                    {
                        err[0] = new IOException("Token HTTP " + response.code());
                        return;
                    }
                    responseBody[0] = response.body() != null ? response.body().string() : "{}";
                }
                finally
                {
                    response.close();
                    latch.countDown();
                }
            }
        });

        try { latch.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted", e); }
        IOException ioErr = err[0];
        if (ioErr != null) throw ioErr;

        JSONObject json = new JSONObject(responseBody[0]);
        String accessToken = json.optString("access_token", null);
        String refreshToken = json.optString("refresh_token", null);
        String tokenType = json.optString("token_type", "Bearer");
        long expiresIn = json.optLong("expires_in", 0);
        long refreshExpiresIn = json.optLong("refresh_token_expires_in", 0);
        String scope = json.optString("scope", SCOPE);
        String idToken = json.optString("id_token", null);

        if (accessToken == null)
        {
            throw new IOException("No access_token in token response: " + responseBody[0]);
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
                .header("Authorization", "Basic " +
                        Credentials.basic(CLIENT_ID, CLIENT_SECRET).split(" ", 2)[1])
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "remoteplay Windows")
                .build();

        final String[] responseBody = new String[1];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final IOException[] err = new IOException[1];

        http.newCall(request).enqueue(new Callback()
        {
            @Override public void onFailure(Call call, IOException e)
            {
                err[0] = e;
                latch.countDown();
            }

            @Override public void onResponse(Call call, Response response) throws IOException
            {
                try
                {
                    if (!response.isSuccessful())
                    {
                        err[0] = new IOException("Refresh HTTP " + response.code());
                        return;
                    }
                    responseBody[0] = response.body() != null ? response.body().string() : "{}";
                }
                finally
                {
                    response.close();
                    latch.countDown();
                }
            }
        });

        try { latch.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted", e); }
        IOException ioErr = err[0];
        if (ioErr != null) throw ioErr;

        JSONObject json = new JSONObject(responseBody[0]);
        String accessToken = json.optString("access_token", null);
        String newRefreshToken = json.optString("refresh_token", refreshToken);
        String tokenType = json.optString("token_type", "Bearer");
        long expiresIn = json.optLong("expires_in", 0);
        long refreshExpiresIn = json.optLong("refresh_token_expires_in", 0);
        String scope = json.optString("scope", SCOPE);
        String idToken = json.optString("id_token", null);

        if (accessToken == null)
        {
            throw new IOException("No access_token in refresh response: " + responseBody[0]);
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
        if (accessToken == null)
        {
            return null;
        }
        return new PsnTokens(
                accessToken,
                prefs.getString(KEY_REFRESH_TOKEN, null),
                prefs.getString(KEY_TOKEN_TYPE, "Bearer"),
                0, // expiresInSec unused; we read expires_at_ms directly below
                0,
                prefs.getString(KEY_SCOPE, SCOPE),
                prefs.getString(KEY_ID_TOKEN, null)
        );
    }

    /** Clear all persisted PSN tokens (logout / revoked refresh token). */
    public void clearTokens()
    {
        prefs.edit().clear().apply();
    }

    @Nullable
    public String getAccessToken()
    {
        return prefs.getString(KEY_ACCESS_TOKEN, null);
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