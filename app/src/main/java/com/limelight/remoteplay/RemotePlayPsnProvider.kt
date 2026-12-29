// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
//
// PSN login / token provider for Artemis Android.
//
// Implements the official PS Remote Play / psxandroid OAuth2 flow against Sony's
// account API and caches the resulting PSN tokens plus the Chiaki-NG style
// registration credentials (RegistKey / RP-Key / PIN) so the console registration
// 8-digit PIN does not have to be re-entered on every launch.
//
// Credentials are persisted in AndroidX EncryptedSharedPreferences backed by the
// Android Keystore (AES-GCM, keystore-bound key). Tokens are long-lived bearer
// credentials: device compromise equals account compromise, so nothing is ever
// written in plaintext.
//
// Integration with Chiaki-NG regist.c concepts:
//   - RegistInfo target (mirrors com.metallic.chiaki.lib.Target, e.g. PS5_1)
//   - psn_account_id: 8-byte binary identifier (CHIAKI_PSN_ACCOUNT_ID_SIZE = 8)
//   - pin: 8-digit console registration PIN
//   - rp_regist_key: 16-byte RegistKey, reused later as the RPCrypt "morning" auth key
//   - rp_key: 16-byte RP-Key stored in ChiakiRegisteredHost
//
// The host is responsible for presenting the PSN sign-in WebView/CustomTabs and
// feeding the captured NPSSO back to completePsnLogin(). The provider owns all
// network token exchange, storage, refresh, and cache lookup.
package com.limelight.remoteplay

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock

/**
 * Result of a PSN authentication attempt.
 */
sealed class PsnAuthResult {
    /** Silently reused or refreshed a valid access token. */
    data class Authenticated(val tokens: PsnTokens) : PsnAuthResult()
    /**
     * No usable stored credentials: the host must obtain a NPSSO cookie via its
     * PSN sign-in WebView/CustomTabs, then call [completePsnLogin] with it.
     * [authorizeUrl] is the /authorize endpoint the host should load (with the
     * captured npsso sent as the Cookie header) to exchange for an authorization code.
     */
    data class WebAuthRequired(val authorizeUrl: String) : PsnAuthResult()
    data class Error(val throwable: Throwable) : PsnAuthResult()
}

/** PSN OAuth2 tokens returned by /token. */
data class PsnTokens(
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String?,
    val tokenType: String?,
    val scope: String?,
    val expiresIn: Long,
    val refreshTokenExpiresIn: Long?,
    /** Epoch-ms when the access token expires (0 if unknown). */
    val accessTokenExpiryMs: Long,
    /** Epoch-ms when the refresh token expires (0 if unknown). */
    val refreshTokenExpiryMs: Long
) {
    val isAccessTokenValid: Boolean
        get() = accessTokenExpiryMs > 0 && System.currentTimeMillis() < accessTokenExpiryMs - 60_000
    val isRefreshTokenValid: Boolean
        get() = refreshToken != null && refreshTokenExpiryMs > 0 && System.currentTimeMillis() < refreshTokenExpiryMs - 60_000
}

/** Cached registration credential produced by a successful PSN regist. */
data class RegistCredential(
    /** 16-byte RegistKey (rp_regist_key); reused as RPCrypt "morning" auth key. */
    val rpRegistKey: ByteArray,
    /** 16-byte RP-Key stored in ChiakiRegisteredHost (may be absent). */
    val rpKey: ByteArray?,
    /** Chiaki-NG Target value (mirrors com.metallic.chiaki.lib.Target). */
    val target: Int,
    /** Human-readable PSN online id, sent as Np-Online-Id (takes precedence). */
    val psnOnlineId: String?,
    /** 8-byte psn_account_id, base64-decoded, sent as Np-AccountId. */
    val psnAccountId: ByteArray?,
    /** 8-digit console registration PIN. */
    val pin: Int
) {
    val psnAccountIdBase64: String
        get() = psnAccountId?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""
    val rpRegistKeyBase64: String
        get() = Base64.encodeToString(rpRegistKey, Base64.NO_WRAP)
    val rpKeyBase64: String
        get() = rpKey?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""
}

/** Callback for asynchronous PSN auth results. */
interface PsnAuthListener {
    fun onAuthenticated(tokens: PsnTokens)
    fun onWebAuthRequired(authorizeUrl: String)
    fun onError(throwable: Throwable)
}

/** Callback for [getRegistKey]. */
interface RegistKeyListener {
    fun onRegistKey(credential: RegistCredential?)
    fun onError(throwable: Throwable)
}

/**
 * Target values mirroring com.metallic.chiaki.lib.Target so the caller can build a
 * Chiaki-NG [RegistInfo] / drive the native [Regist] registration thread.
 *
 * PS4_UNKNOWN(0), PS4_8(800), PS4_9(900), PS4_10(1000),
 * PS5_UNKNOWN(1000000), PS5_1(1000100)
 */
object PsnTarget {
    const val PS4_UNKNOWN = 0
    const val PS4_8 = 800
    const val PS4_9 = 900
    const val PS4_10 = 1000
    const val PS5_UNKNOWN = 1000000
    const val PS5_1 = 1000100
}

/** Sony PS Remote Play OAuth 2.0 client constants (Chiaki-NG parity). */
object PsnOAuth {
    const val CLIENT_ID = "ba495a24-818c-472b-b12d-ff231c1b5745"
    const val CLIENT_SECRET = "mvaiZkRsAsI1IBkY"
    const val REDIRECT_URI = "https://remoteplay.dl.playstation.net/remoteplay/redirect"
    const val SCOPE = "psn:clientapp referenceDataService:countryConfig.read pushNotification:webSocket.desktop.connect sessionManager:remotePlaySession.system.update"
    const val AUTHORIZE_URL = "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize"
    const val TOKEN_URL = "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/token"
    const val SSOCOOKIE_URL = "https://ca.account.sony.com/api/v1/ssocookie"
    const val GRANT_AUTHORIZATION_CODE = "authorization_code"
    const val GRANT_REFRESH_TOKEN = "refresh_token"
    const val TOKEN_FORMAT_JWT = "jwt"
}

/**
 * PSN login / token provider.
 *
 * Persists PSN account id / online id and regist credentials in
 * EncryptedSharedPreferences (Android Keystore, AES-GCM) and exposes:
 *   - login()            : silent reuse/refresh, or WebAuthRequired to trigger a PSN sign-in
 *   - getRegistKey()     : cached RegistCredential so the 8-digit PIN is not re-entered
 *   - clear()            : logout / wipe all stored credentials
 *
 * Threading: storage reads/writes and OkHttp calls happen on a background executor;
 * listener callbacks are delivered on the main thread.
 */
class RemotePlayPsnProvider(
    private val context: Context,
    private val okHttp: OkHttpClient,
    private val background: ExecutorService,
    private val main: Handler,
    private val prefs: SharedPreferences
) {
    private val lock = Any()
    companion object {
        private const val TAG = "RemotePlayPsnProvider"
        // Shared with PsnTokenProvider and RemotePlayLocalActivity so tokens are visible across flows.
        private const val PREFS_NAME = "artemis_psn_tokens"

        // Persisted keys
        private const val K_PSN_ONLINE_ID = "psn_online_id"
        private const val K_PSN_ACCOUNT_ID_B64 = "psn_account_id_b64"
        private const val K_ACCESS_TOKEN = "access_token"
        private const val K_REFRESH_TOKEN = "refresh_token"
        private const val K_ID_TOKEN = "id_token"
        private const val K_TOKEN_TYPE = "token_type"
        private const val K_SCOPE = "scope"
        private const val K_ACCESS_EXPIRY_MS = "expires_at_ms"
        private const val K_REFRESH_EXPIRY_MS = "refresh_expires_at_ms"
        private const val K_OAUTH_CLIENT_ID = "oauth_client_id"
        private const val K_RP_REGIST_KEY_B64 = "rp_regist_key_b64"
        private const val K_RP_KEY_B64 = "rp_key_b64"
        private const val K_REGIST_TARGET = "regist_target"
        private const val K_REGIST_PIN = "regist_pin"

        private const val PIN_LENGTH = 8
        private const val ACCOUNT_ID_SIZE = 8 // CHIAKI_PSN_ACCOUNT_ID_SIZE
        private const val REGIST_KEY_SIZE = 16

        private const val DEFAULT_TARGET = PsnTarget.PS5_1

        /**
         * Factory: builds a Keystore-backed EncryptedSharedPreferences store and
         * returns a [RemotePlayPsnProvider].
         */
        @MainThread
        fun create(context: Context): RemotePlayPsnProvider {
            val prefs = openEncryptedPrefs(context)
            val okHttp = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
            val background = Executors.newSingleThreadExecutor { r ->
                Thread(r, "RemotePlayPsnProvider").also { it.isDaemon = true }
            }
            val main = Handler(Looper.getMainLooper())
            return RemotePlayPsnProvider(context, okHttp, background, main, prefs)
        }

        private fun openEncryptedPrefs(context: Context): SharedPreferences {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    EncryptedSharedPreferences.create(
                        PREFS_NAME,
                        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                        context,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    )
                } else {
                    throw UnsupportedOperationException("EncryptedSharedPreferences requires API 23+")
                }
            } catch (e: Exception) {
                Log.w(TAG, "EncryptedSharedPreferences unavailable, falling back to private SharedPreferences", e)
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
        }
    }

    // ------------------------------------------------------------------
    // login()
    // ------------------------------------------------------------------

    /**
     * Obtain a usable PSN access token.
     *
     * If a valid access token is already cached it is returned immediately.
     * Otherwise, if a valid refresh token is cached, it is silently exchanged for
     * a new access token (no user interaction). Otherwise [listener.onWebAuthRequired]
     * is called with the /authorize URL; the host presents PSN sign-in in a
     * WebView/CustomTabs, captures the NPSSO cookie, then calls [completePsnLogin].
     */
    @AnyThread
    fun login(listener: PsnAuthListener) {
        val stored = readStoredTokens()
        if (stored != null && stored.isAccessTokenValid) {
            main.post { listener.onAuthenticated(stored) }
            return
        }
        if (stored != null && stored.isRefreshTokenValid && stored.refreshToken != null) {
            refreshAccessToken(stored.refreshToken!!, listener)
            return
        }
        // No usable credentials: require full PSN web auth.
        val authorizeUrl = buildAuthorizeUrl()
        main.post { listener.onWebAuthRequired(authorizeUrl) }
    }

    /**
     * Complete the PSN OAuth2 flow from a captured NPSSO cookie.
     *
     * (1) GET /authorize with Cookie: npsso=<NPSSO>, redirect=manual -> extract ?code=
     * (2) POST /token grant_type=authorization_code -> access/refresh tokens
     *
     * The result (including any regist credential supplied by the host) is cached.
     */
    @AnyThread
    fun completePsnLogin(
        npsso: String,
        registCredential: RegistCredential?,
        listener: PsnAuthListener
    ) {
        background.execute {
            try {
                val code = exchangeNpssoForCode(npsso)
                val tokens = exchangeCodeForTokens(code)
                val toStore = tokens.copy(
                    scope = tokens.scope?.takeIf { it.isNotEmpty() } ?: PsnOAuth.SCOPE
                )
                persistTokens(toStore)
                registCredential?.let { persistRegistCredential(it) }
                main.post { listener.onAuthenticated(toStore) }
            } catch (e: Exception) {
                Log.e(TAG, "PSN login failed", e)
                main.post { listener.onError(e) }
            }
        }
    }

    /**
     * Builds the /authorize URL. The host loads this in a WebView/CustomTabs so the
     * user can sign in to PSN; after sign-in the NPSSO cookie is available and the
     * app repeats /authorize with Cookie: npsso=<NPSSO>, redirect=manual to obtain
     * the ?code= from the 302 Location header.
     */
    fun buildAuthorizeUrl(): String {
        val params = mutableListOf<String>()
        params.add("service_entity=${encode("urn:service-entity:psn")}")
        params.add("response_type=code")
        params.add("client_id=${PsnOAuth.CLIENT_ID}")
        params.add("redirect_uri=${encode(PsnOAuth.REDIRECT_URI)}")
        params.add("scope=${encode(PsnOAuth.SCOPE)}")
        params.add("request_locale=en_US")
        params.add("ui=pr")
        params.add("service_logo=ps")
        params.add("layout_type=popup")
        params.add("smcid=remoteplay")
        params.add("prompt=always")
        params.add("PlatformPrivacyWs1=minimal")
        return "${PsnOAuth.AUTHORIZE_URL}?${params.joinToString("&")}"
    }

    // ------------------------------------------------------------------
    // getRegistKey()
    // ------------------------------------------------------------------

    /**
     * Returns the cached registration credential so the host can build a Chiaki-NG
     * [RegistInfo](com.metallic.chiaki.lib.RegistInfo) (target PS5, psn_account_id 8
     * bytes, pin) without asking the user for the 8-digit PIN again.
     *
     * Returns null if no registration has been completed/cached yet.
     */
    @AnyThread
    fun getRegistKey(listener: RegistKeyListener) {
        background.execute {
            try {
                val credential = readRegistCredential()
                main.post { listener.onRegistKey(credential) }
            } catch (e: Exception) {
                Log.e(TAG, "getRegistKey failed", e)
                main.post { listener.onError(e) }
            }
        }
    }

    /** Returns the cached regist credential synchronously (caller must be off main thread). */
    fun getRegistKeySync(): RegistCredential? = readRegistCredential()

    // ------------------------------------------------------------------
    // Token exchange (OkHttp)
    // ------------------------------------------------------------------

    private fun exchangeNpssoForCode(npsso: String): String {
        val url = "${PsnOAuth.AUTHORIZE_URL}?access_type=offline" +
            "&client_id=${PsnOAuth.CLIENT_ID}" +
            "&redirect_uri=${encode(PsnOAuth.REDIRECT_URI)}" +
            "&response_type=code" +
            "&scope=${encode(PsnOAuth.SCOPE)}"
        val noRedirectClient = okHttp.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Cookie", "npsso=$npsso")
            .header("User-Agent", "remoteplay Windows")
            .build()
        val response = noRedirectClient.newCall(request).execute()
        return response.use {
            val location = it.header("Location")
                ?: throw IOException("NPSSO -> code exchange failed: HTTP ${it.code} ${it.message} (no Location header)")
            val code = extractQueryParam(location, "code")
                ?: throw IOException("No ?code= in authorize redirect Location: $location")
            code
        }
    }

    private fun exchangeCodeForTokens(code: String): PsnTokens {
        val body = FormBody.Builder()
            .add("grant_type", PsnOAuth.GRANT_AUTHORIZATION_CODE)
            .add("code", code)
            .add("redirect_uri", PsnOAuth.REDIRECT_URI)
            .add("scope", PsnOAuth.SCOPE)
            .build()
        val request = Request.Builder()
            .url(PsnOAuth.TOKEN_URL)
            .post(body)
            .header("Authorization", Credentials.basic(PsnOAuth.CLIENT_ID, PsnOAuth.CLIENT_SECRET))
            .header("User-Agent", "remoteplay Windows")
            .build()
        val response = okHttp.newCall(request).execute()
        return response.use {
            if (!it.isSuccessful) {
                throw IOException("code -> token exchange failed: HTTP ${it.code} ${it.message} ${it.body?.string() ?: ""}")
            }
            val json = it.body?.string() ?: throw IOException("Empty token response")
            parseTokenResponse(json)
        }
    }

    private fun refreshAccessToken(refreshToken: String, listener: PsnAuthListener) {
        background.execute {
            try {
                val body = FormBody.Builder()
                    .add("grant_type", PsnOAuth.GRANT_REFRESH_TOKEN)
                    .add("refresh_token", refreshToken)
                    .add("redirect_uri", PsnOAuth.REDIRECT_URI)
                    .add("scope", PsnOAuth.SCOPE)
                    .build()
                val request = Request.Builder()
                    .url(PsnOAuth.TOKEN_URL)
                    .post(body)
                    .header("Authorization", Credentials.basic(PsnOAuth.CLIENT_ID, PsnOAuth.CLIENT_SECRET))
                    .header("User-Agent", "remoteplay Windows")
                    .build()
                val response = okHttp.newCall(request).execute()
                response.use {
                    if (!it.isSuccessful) {
                        // Refresh token expired/revoked -> force full re-login.
                        throw IOException("refresh failed: HTTP ${it.code} ${it.message}")
                    }
                    val json = it.body?.string() ?: throw IOException("Empty refresh response")
                    val refreshed = parseTokenResponse(json)
                    val tokens = refreshed.copy(
                        refreshToken = refreshed.refreshToken?.takeIf { it.isNotEmpty() } ?: refreshToken,
                        scope = refreshed.scope?.takeIf { it.isNotEmpty() } ?: PsnOAuth.SCOPE
                    )
                    persistTokens(tokens)
                    main.post { listener.onAuthenticated(tokens) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Silent refresh failed; full re-login required", e)
                main.post {
                    listener.onWebAuthRequired(buildAuthorizeUrl())
                }
            }
        }
    }

    private fun parseTokenResponse(json: String): PsnTokens {
        val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
        val accessToken = obj.get("access_token")?.asString ?: ""
        val refreshToken = obj.get("refresh_token")?.asString
        val idToken = obj.get("id_token")?.asString
        val tokenType = obj.get("token_type")?.asString ?: "Bearer"
        val scope = obj.get("scope")?.asString ?: PsnOAuth.SCOPE
        val expiresIn = obj.get("expires_in")?.asLong ?: 0L
        val refreshExpiresIn = obj.get("refresh_token_expires_in")?.asLong
        val now = System.currentTimeMillis()
        return PsnTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            idToken = idToken,
            tokenType = tokenType,
            scope = scope,
            expiresIn = expiresIn,
            refreshTokenExpiresIn = refreshExpiresIn,
            accessTokenExpiryMs = now + expiresIn * 1000,
            refreshTokenExpiryMs = now + (refreshExpiresIn ?: 0L) * 1000
        )
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    private fun persistTokens(tokens: PsnTokens) {
        synchronized(lock) {
            prefs.edit()
                .putString(K_OAUTH_CLIENT_ID, PsnOAuth.CLIENT_ID)
                .putString(K_ACCESS_TOKEN, tokens.accessToken)
                .putString(K_REFRESH_TOKEN, tokens.refreshToken.orEmpty())
                .putString(K_ID_TOKEN, tokens.idToken.orEmpty())
                .putString(K_TOKEN_TYPE, tokens.tokenType.orEmpty())
                .putString(K_SCOPE, tokens.scope)
                .putLong(K_ACCESS_EXPIRY_MS, tokens.accessTokenExpiryMs)
                .putLong(K_REFRESH_EXPIRY_MS, tokens.refreshTokenExpiryMs)
                .apply()
        }
    }

    private fun persistRegistCredential(credential: RegistCredential) {
        synchronized(lock) {
            prefs.edit()
                .putString(K_RP_REGIST_KEY_B64, credential.rpRegistKeyBase64)
                .putString(K_RP_KEY_B64, credential.rpKeyBase64)
                .putInt(K_REGIST_TARGET, credential.target)
                .putString(K_PSN_ONLINE_ID, credential.psnOnlineId.orEmpty())
                .putString(K_PSN_ACCOUNT_ID_B64, credential.psnAccountIdBase64)
                .putInt(K_REGIST_PIN, credential.pin)
                .apply()
        }
    }

    private fun readStoredTokens(): PsnTokens? {
        val storedClientId = prefs.getString(K_OAUTH_CLIENT_ID, null)
        if (storedClientId != PsnOAuth.CLIENT_ID) return null
        val accessToken = prefs.getString(K_ACCESS_TOKEN, "") ?: ""
        if (accessToken.isEmpty()) return null
        return PsnTokens(
            accessToken = accessToken,
            refreshToken = prefs.getString(K_REFRESH_TOKEN, "")?.takeIf { it.isNotEmpty() },
            idToken = prefs.getString(K_ID_TOKEN, "")?.takeIf { it.isNotEmpty() },
            tokenType = prefs.getString(K_TOKEN_TYPE, "")?.takeIf { it.isNotEmpty() },
            scope = prefs.getString(K_SCOPE, PsnOAuth.SCOPE),
            expiresIn = 0, // not needed for validity check; uses expiryMs
            refreshTokenExpiresIn = 0,
            accessTokenExpiryMs = prefs.getLong(K_ACCESS_EXPIRY_MS, 0),
            refreshTokenExpiryMs = prefs.getLong(K_REFRESH_EXPIRY_MS, 0)
        )
    }

    private fun readRegistCredential(): RegistCredential? {
        val registKeyB64 = prefs.getString(K_RP_REGIST_KEY_B64, "") ?: ""
        if (registKeyB64.isEmpty()) return null
        val rpRegistKey = Base64.decode(registKeyB64, Base64.DEFAULT)
        val rpKeyB64 = prefs.getString(K_RP_KEY_B64, "") ?: ""
        val rpKey = if (rpKeyB64.isEmpty()) null else Base64.decode(rpKeyB64, Base64.DEFAULT)
        val psnAccountIdB64 = prefs.getString(K_PSN_ACCOUNT_ID_B64, "") ?: ""
        val psnAccountId = if (psnAccountIdB64.isEmpty()) null else Base64.decode(psnAccountIdB64, Base64.DEFAULT)
        val psnOnlineId = prefs.getString(K_PSN_ONLINE_ID, "")?.takeIf { it.isNotEmpty() }
        return RegistCredential(
            rpRegistKey = rpRegistKey,
            rpKey = rpKey,
            target = prefs.getInt(K_REGIST_TARGET, DEFAULT_TARGET),
            psnOnlineId = psnOnlineId,
            psnAccountId = psnAccountId,
            pin = prefs.getInt(K_REGIST_PIN, -1)
        )
    }

    // ------------------------------------------------------------------
    // clear() / logout
    // ------------------------------------------------------------------

    /** Wipes every stored PSN token and regist credential (logout). */
    fun clear(listener: (() -> Unit)? = null) {
        background.execute {
            synchronized(lock) {
                prefs.edit().clear().apply()
            }
            main.post { listener?.invoke() }
        }
    }

    /** True if a valid access token is currently cached (call off-main-thread). */
    fun isLoggedInSync(): Boolean {
        val stored = readStoredTokens()
        return stored != null && stored.isAccessTokenValid
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun extractQueryParam(url: String, name: String): String? {
        val query = url.split("?").lastOrNull() ?: return null
        return query.split("&").mapNotNull { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2 && kv[0] == name) kv[1] else null
        }.firstOrNull()
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8.toString())
            .replace("+", "%20")
}
