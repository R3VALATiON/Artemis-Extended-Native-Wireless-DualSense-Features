package com.limelight.psn;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Looper;
import android.util.Base64;

import androidx.test.core.app.ApplicationProvider;

import com.limelight.remoteplay.PsnOAuth;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

@Config(sdk = 33)
@RunWith(RobolectricTestRunner.class)
public class PsnTokenProviderTest
{
    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");

    private Context context;
    private SharedPreferences prefs;

    @Before
    public void setUp()
    {
        context = ApplicationProvider.getApplicationContext();
        prefs = context.getSharedPreferences("test_psn_tokens", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        context.getSharedPreferences(PsnTokenProvider.PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    /* ------------------------------------------------------------------ */
    /* Authorize URL & OAuth constants parity                             */
    /* ------------------------------------------------------------------ */

    @Test
    public void buildBrowserAuthorizeUrl_matchesChiakiNgContract()
    {
        Locale prev = Locale.getDefault();
        try
        {
            Locale.setDefault(Locale.US);
            String url = PsnTokenProvider.buildBrowserAuthorizeUrl();
            assertTrue(url.startsWith(PsnTokenProvider.AUTHORIZE_URL + "?"));
            assertFalse("Scopes should use %20 rather than +", url.contains("+"));

            Uri uri = Uri.parse(url);
            assertEquals("urn:service-entity:psn", uri.getQueryParameter("service_entity"));
            assertEquals("code", uri.getQueryParameter("response_type"));
            assertEquals(PsnTokenProvider.CLIENT_ID, uri.getQueryParameter("client_id"));
            assertEquals(PsnTokenProvider.REDIRECT_URI, uri.getQueryParameter("redirect_uri"));
            assertEquals(PsnTokenProvider.SCOPE, uri.getQueryParameter("scope"));
            String duid = uri.getQueryParameter("duid");
            assertNotNull("duid query parameter is required for Sony push WS / holepunch", duid);
            assertEquals(48, duid.length());
            assertTrue(duid.startsWith("0000000700410080"));
            assertEquals("en_US", uri.getQueryParameter("request_locale"));
            assertEquals("pr", uri.getQueryParameter("ui"));
            assertEquals("ps", uri.getQueryParameter("service_logo"));
            assertEquals("popup", uri.getQueryParameter("layout_type"));
            assertEquals("remoteplay", uri.getQueryParameter("smcid"));
            assertEquals("always", uri.getQueryParameter("prompt"));
            assertEquals("minimal", uri.getQueryParameter("PlatformPrivacyWs1"));

            Locale.setDefault(Locale.JAPAN);
            Uri jpUri = Uri.parse(PsnTokenProvider.buildBrowserAuthorizeUrl());
            assertEquals("ja_JP", jpUri.getQueryParameter("request_locale"));
        }
        finally
        {
            Locale.setDefault(prev);
        }
    }

    @Test
    public void remotePlayPsnProviderConstants_matchPsnTokenProvider()
    {
        assertEquals(PsnTokenProvider.CLIENT_ID, PsnOAuth.CLIENT_ID);
        assertEquals("mvaiZkRsAsI1IBkY", PsnOAuth.CLIENT_SECRET);
        assertEquals(PsnTokenProvider.AUTHORIZE_URL, PsnOAuth.AUTHORIZE_URL);
        assertEquals(PsnTokenProvider.TOKEN_URL, PsnOAuth.TOKEN_URL);
        assertEquals(PsnTokenProvider.REDIRECT_URI, PsnOAuth.REDIRECT_URI);
        assertEquals(PsnTokenProvider.SCOPE, PsnOAuth.SCOPE);
    }

    /* ------------------------------------------------------------------ */
    /* Authorization code extraction                                      */
    /* ------------------------------------------------------------------ */

    @Test
    public void extractCodeFromInput_handlesRedirectUrlsAndRawCodes()
    {
        assertEquals("v3.AbCdEf123", PsnTokenProvider.extractCodeFromInput(
                "https://remoteplay.dl.playstation.net/remoteplay/redirect?code=v3.AbCdEf123&cid=test-cid"));
        assertEquals("customCode99", PsnTokenProvider.extractCodeFromInput(
                "com.scee.psxandroid.scecompcall://redirect?code=customCode99"));
        assertEquals("queryOnly", PsnTokenProvider.extractCodeFromInput("?code=queryOnly&state=1"));
        assertEquals("kvOnly", PsnTokenProvider.extractCodeFromInput("code=kvOnly"));
        assertEquals("fragCode", PsnTokenProvider.extractCodeFromInput(
                "https://remoteplay.dl.playstation.net/remoteplay/redirect#code=fragCode"));
        assertEquals("v3.RawToken-42_ok", PsnTokenProvider.extractCodeFromInput("  v3.RawToken-42_ok  "));

        assertNull(PsnTokenProvider.extractCodeFromInput(null));
        assertNull(PsnTokenProvider.extractCodeFromInput(""));
        assertNull(PsnTokenProvider.extractCodeFromInput("   "));
        assertNull(PsnTokenProvider.extractCodeFromInput(
                "https://remoteplay.dl.playstation.net/remoteplay/redirect?error=access_denied"));
        assertNull(PsnTokenProvider.extractCodeFromInput("not a valid code string"));
    }

    /* ------------------------------------------------------------------ */
    /* Account ID 64-bit unsigned little-endian Base64 encoding           */
    /* ------------------------------------------------------------------ */

    @Test
    public void encodeAccountIdBase64_encodesUnsigned64BitLittleEndian()
    {
        assertEquals("AAAAAAAAAAA=", PsnTokenProvider.encodeAccountIdBase64("0"));
        assertEquals("AQAAAAAAAAA=", PsnTokenProvider.encodeAccountIdBase64("1"));
        assertEquals("AgEAAAAAAAA=", PsnTokenProvider.encodeAccountIdBase64("258"));

        // 64-bit signed value
        long signedId = 5123456789012345678L;
        byte[] expectedLe = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(signedId).array();
        String b64 = PsnTokenProvider.encodeAccountIdBase64(Long.toString(signedId));
        assertArrayEquals(expectedLe, Base64.decode(b64, Base64.DEFAULT));

        // Unsigned value > Long.MAX_VALUE: 2^63 = 9223372036854775808
        String b64HighBit = PsnTokenProvider.encodeAccountIdBase64("9223372036854775808");
        assertArrayEquals(new byte[]{0, 0, 0, 0, 0, 0, 0, (byte) 0x80}, Base64.decode(b64HighBit, Base64.DEFAULT));

        // Unsigned max uint64: 2^64 - 1 = 18446744073709551615
        assertEquals("//////////8=", PsnTokenProvider.encodeAccountIdBase64("18446744073709551615"));
    }

    @Test
    public void encodeAccountIdBase64_rejectsInvalidInputs()
    {
        String[] invalid = {
                null,
                "",
                "   ",
                "-1",
                "abc123",
                "123.45",
                "18446744073709551616" // 2^64 (overflow)
        };
        for (String input : invalid)
        {
            try
            {
                PsnTokenProvider.encodeAccountIdBase64(input);
                fail("Expected IllegalArgumentException for input: " + input);
            }
            catch (IllegalArgumentException expected)
            {
                // expected
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Cloud console discovery JSON parsing                               */
    /* ------------------------------------------------------------------ */

    @Test
    public void parseCloudClientsJson_parsesConsolesAndRemotePlayFlag()
    {
        String json = "{"
                + "\"clients\": ["
                + "  {"
                + "    \"duid\": \"0000000700410080aabbccddeeff00112233445566778899aabbccddeeff0011\","
                + "    \"platform\": \"PS5\","
                + "    \"device\": {"
                + "      \"name\": \"Living Room PS5\","
                + "      \"enabledFeatures\": [\"remoteDownload\", \"remotePlay\"]"
                + "    }"
                + "  },"
                + "  {"
                + "    \"duid\": \"1111111111111111222222222222222233333333333333334444444444444444\","
                + "    \"device\": {"
                + "      \"name\": \"Bedroom PS5\","
                + "      \"model\": \"PS5\","
                + "      \"enabledFeatures\": [\"remoteDownload\"]"
                + "    }"
                + "  },"
                + "  {"
                + "    \"duid\": \"\","
                + "    \"device\": {\"name\": \"Missing DUID\"}"
                + "  }"
                + "]"
                + "}";

        List<PsnTokenProvider.PsnConsoleDevice> devices = PsnTokenProvider.parseCloudClientsJson(json);
        assertEquals(2, devices.size());

        PsnTokenProvider.PsnConsoleDevice first = devices.get(0);
        assertEquals("0000000700410080aabbccddeeff00112233445566778899aabbccddeeff0011", first.duid);
        assertEquals("Living Room PS5", first.name);
        assertEquals("PS5", first.platform);
        assertTrue(first.remotePlayEnabled);

        PsnTokenProvider.PsnConsoleDevice second = devices.get(1);
        assertEquals("Bedroom PS5", second.name);
        assertEquals("PS5", second.platform);
        assertFalse(second.remotePlayEnabled);
    }

    @Test
    public void parseCloudClientsJson_handlesEmptyAndMalformedGracefully()
    {
        assertTrue(PsnTokenProvider.parseCloudClientsJson(null).isEmpty());
        assertTrue(PsnTokenProvider.parseCloudClientsJson("").isEmpty());
        assertTrue(PsnTokenProvider.parseCloudClientsJson("{}").isEmpty());
        assertTrue(PsnTokenProvider.parseCloudClientsJson("{\"clients\":[]}").isEmpty());
        assertTrue(PsnTokenProvider.parseCloudClientsJson("not-json").isEmpty());
    }

    /* ------------------------------------------------------------------ */
    /* Client DUID generation & persistence                               */
    /* ------------------------------------------------------------------ */

    @Test
    public void getOrCreateClientDuid_formatAndPersistence()
    {
        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, new OkHttpClient());
        String duid1 = provider.getOrCreateClientDuid();
        assertNotNull(duid1);
        assertEquals(48, duid1.length());
        assertTrue(duid1.startsWith("0000000700410080"));
        assertTrue(duid1.matches("[0-9a-f]{48}"));

        // Persisted across calls and instances
        assertEquals(duid1, provider.getOrCreateClientDuid());
        PsnTokenProvider provider2 = new PsnTokenProvider(context, prefs, new OkHttpClient());
        assertEquals(duid1, provider2.getOrCreateClientDuid());

        // Corrupted DUID gets regenerated cleanly
        prefs.edit().putString(PsnTokenProvider.KEY_CLIENT_DUID, "BAD_DUID").commit();
        String regenerated = provider2.getOrCreateClientDuid();
        assertEquals(48, regenerated.length());
        assertTrue(regenerated.startsWith("0000000700410080"));
        assertTrue(regenerated.matches("[0-9a-f]{48}"));
    }

    /* ------------------------------------------------------------------ */
    /* OAuth client ID migration guard & clearTokens                      */
    /* ------------------------------------------------------------------ */

    @Test
    public void clientIdMigrationGuard_rejectsLegacyCredentials()
    {
        long futureMs = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1);
        prefs.edit()
                .putString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, "09515159-7237-4370-9b40-3806e67c0891")
                .putString(PsnTokenProvider.KEY_ACCESS_TOKEN, "legacy-access-token")
                .putString(PsnTokenProvider.KEY_REFRESH_TOKEN, "legacy-refresh-token")
                .putLong(PsnTokenProvider.KEY_EXPIRES_AT_MS, futureMs)
                .putLong(PsnTokenProvider.KEY_REFRESH_EXPIRES_AT_MS, futureMs)
                .putString(PsnTokenProvider.KEY_PSN_USER_ID, "12345")
                .putString(PsnTokenProvider.KEY_PSN_ONLINE_ID, "LegacyUser")
                .putString(PsnTokenProvider.KEY_PSN_ACCOUNT_ID_B64, "OTAAAAAAAAA=")
                .commit();

        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, new OkHttpClient());
        assertFalse(provider.hasStoredCredentials());
        assertNull(provider.getCachedAccessToken());
        assertNull(provider.getCachedAccountIdBase64());
        assertNull(provider.getCachedOnlineId());
        assertNull(provider.getCachedUserId());
        assertNull(provider.getValidTokens());

        // Missing oauth_client_id is also rejected
        prefs.edit().remove(PsnTokenProvider.KEY_OAUTH_CLIENT_ID).commit();
        assertFalse(provider.hasStoredCredentials());
        assertNull(provider.getCachedAccessToken());

        // Matching CLIENT_ID is accepted
        prefs.edit().putString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, PsnTokenProvider.CLIENT_ID).commit();
        assertTrue(provider.hasStoredCredentials());
        assertEquals("legacy-access-token", provider.getCachedAccessToken());
        assertEquals("OTAAAAAAAAA=", provider.getCachedAccountIdBase64());
        assertEquals("LegacyUser", provider.getCachedOnlineId());
        assertEquals("12345", provider.getCachedUserId());
    }

    @Test
    public void clearTokens_clearsAuthFieldsAndPreservesClientDuid()
    {
        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, new OkHttpClient());
        String duid = provider.getOrCreateClientDuid();

        long futureMs = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1);
        prefs.edit()
                .putString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, PsnTokenProvider.CLIENT_ID)
                .putString(PsnTokenProvider.KEY_ACCESS_TOKEN, "tok")
                .putString(PsnTokenProvider.KEY_REFRESH_TOKEN, "ref")
                .putLong(PsnTokenProvider.KEY_EXPIRES_AT_MS, futureMs)
                .putString(PsnTokenProvider.KEY_PSN_USER_ID, "42")
                .putString(PsnTokenProvider.KEY_PSN_ONLINE_ID, "PlayerOne")
                .putString(PsnTokenProvider.KEY_PSN_ACCOUNT_ID_B64, "KgAAAAAAAAA=")
                .commit();

        assertTrue(provider.hasStoredCredentials());
        provider.clearTokens();

        assertFalse(provider.hasStoredCredentials());
        assertNull(provider.getCachedAccessToken());
        assertNull(provider.getCachedAccountIdBase64());
        assertNull(provider.getCachedOnlineId());
        assertNull(provider.getCachedUserId());
        assertEquals(duid, provider.getOrCreateClientDuid());
    }

    /* ------------------------------------------------------------------ */
    /* End-to-end mocked HTTP flows                                       */
    /* ------------------------------------------------------------------ */

    @Test
    public void exchangeCodeForTokens_fetchesAccountIdAndPersistsAll() throws Exception
    {
        List<Request> seenRequests = new ArrayList<>();
        List<String> seenBodies = new ArrayList<>();
        String expectedBasic = Credentials.basic(PsnTokenProvider.CLIENT_ID, "mvaiZkRsAsI1IBkY");

        OkHttpClient mockHttp = new OkHttpClient.Builder()
                .addInterceptor(chain ->
                {
                    Request req = chain.request();
                    seenRequests.add(req);
                    seenBodies.add(readRequestBody(req));
                    String url = req.url().toString();
                    if ("POST".equals(req.method()) && PsnTokenProvider.TOKEN_URL.equals(url))
                    {
                        return jsonResponse(req, 200, "{"
                                + "\"access_token\":\"acc-123\","
                                + "\"refresh_token\":\"ref-456\","
                                + "\"token_type\":\"bearer\","
                                + "\"expires_in\":3600,"
                                + "\"refresh_token_expires_in\":5184000,"
                                + "\"scope\":\"" + PsnTokenProvider.SCOPE + "\""
                                + "}");
                    }
                    if ("GET".equals(req.method()) && (PsnTokenProvider.TOKEN_URL + "/acc-123").equals(url))
                    {
                        return jsonResponse(req, 200, "{"
                                + "\"user_id\":\"5123456789012345678\","
                                + "\"online_id\":\"ArtemisTester\""
                                + "}");
                    }
                    return jsonResponse(req, 404, "{\"error\":\"not_found\"}");
                })
                .build();

        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, mockHttp);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<PsnTokenProvider.PsnTokens> authRef = new AtomicReference<>();
        AtomicReference<String> errRef = new AtomicReference<>();

        provider.exchangeCodeForTokens("auth-code-789", new PsnTokenProvider.PsnAuthListener()
        {
            @Override
            public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens)
            {
                authRef.set(tokens);
                latch.countDown();
            }

            @Override
            public void onPsnError(String error)
            {
                errRef.set(error);
                latch.countDown();
            }
        });

        // Drain Robolectric main looper until background thread posts result.
        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline)
        {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(15);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertNull("Unexpected error: " + errRef.get(), errRef.get());
        PsnTokenProvider.PsnTokens tokens = authRef.get();
        assertNotNull(tokens);
        assertEquals("acc-123", tokens.accessToken);
        assertEquals("ref-456", tokens.refreshToken);
        assertEquals("5123456789012345678", tokens.userId);
        assertEquals("ArtemisTester", tokens.onlineId);
        assertEquals(PsnTokenProvider.encodeAccountIdBase64("5123456789012345678"), tokens.accountIdBase64);
        assertTrue(tokens.accessTokenValid());
        assertTrue(tokens.refreshTokenUsable());

        // Verify exact HTTP calls
        assertEquals(2, seenRequests.size());
        assertEquals(expectedBasic, seenRequests.get(0).header("Authorization"));
        assertTrue(seenBodies.get(0).contains("grant_type=authorization_code"));
        assertTrue(seenBodies.get(0).contains("code=auth-code-789"));
        assertTrue(seenBodies.get(0).contains("redirect_uri="));
        assertTrue(seenBodies.get(0).contains("scope="));
        assertEquals(expectedBasic, seenRequests.get(1).header("Authorization"));

        // Verify persisted values
        assertTrue(provider.hasStoredCredentials());
        assertEquals(PsnTokenProvider.CLIENT_ID, prefs.getString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, null));
        assertEquals("ArtemisTester", provider.getCachedOnlineId());
        assertEquals("5123456789012345678", provider.getCachedUserId());
        assertEquals(tokens.accountIdBase64, provider.getCachedAccountIdBase64());
    }

    @Test
    public void getValidTokens_refreshesExpiredAccessTokenAndBackfillsAccountId()
    {
        long expiredMs = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(5);
        long futureRefreshMs = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
        prefs.edit()
                .putString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, PsnTokenProvider.CLIENT_ID)
                .putString(PsnTokenProvider.KEY_ACCESS_TOKEN, "old-access")
                .putString(PsnTokenProvider.KEY_REFRESH_TOKEN, "valid-refresh")
                .putLong(PsnTokenProvider.KEY_EXPIRES_AT_MS, expiredMs)
                .putLong(PsnTokenProvider.KEY_REFRESH_EXPIRES_AT_MS, futureRefreshMs)
                .commit();

        List<String> urls = new ArrayList<>();
        OkHttpClient mockHttp = new OkHttpClient.Builder()
                .addInterceptor(chain ->
                {
                    Request req = chain.request();
                    urls.add(req.method() + " " + req.url());
                    if ("POST".equals(req.method()) && PsnTokenProvider.TOKEN_URL.equals(req.url().toString()))
                    {
                        String body = readRequestBody(req);
                        assertTrue(body.contains("grant_type=refresh_token"));
                        assertTrue(body.contains("refresh_token=valid-refresh"));
                        return jsonResponse(req, 200, "{"
                                + "\"access_token\":\"fresh-access\","
                                + "\"refresh_token\":\"fresh-refresh\","
                                + "\"expires_in\":3600,"
                                + "\"refresh_token_expires_in\":5184000"
                                + "}");
                    }
                    if ("GET".equals(req.method()) && (PsnTokenProvider.TOKEN_URL + "/fresh-access").equals(req.url().toString()))
                    {
                        return jsonResponse(req, 200, "{\"user_id\":\"258\",\"online_id\":\"RefreshedUser\"}");
                    }
                    return jsonResponse(req, 500, "{}");
                })
                .build();

        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, mockHttp);
        PsnTokenProvider.PsnTokens tokens = provider.getValidTokens();
        assertNotNull(tokens);
        assertEquals("fresh-access", tokens.accessToken);
        assertEquals("fresh-refresh", tokens.refreshToken);
        assertEquals("258", tokens.userId);
        assertEquals("RefreshedUser", tokens.onlineId);
        assertEquals("AgEAAAAAAAA=", tokens.accountIdBase64);
        assertEquals(2, urls.size());
    }

    @Test
    public void fetchPsnConsolesAsync_sendsBearerAndJpHeaderAndParsesConsoles() throws Exception
    {
        long futureMs = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1);
        prefs.edit()
                .putString(PsnTokenProvider.KEY_OAUTH_CLIENT_ID, PsnTokenProvider.CLIENT_ID)
                .putString(PsnTokenProvider.KEY_ACCESS_TOKEN, "live-token")
                .putLong(PsnTokenProvider.KEY_EXPIRES_AT_MS, futureMs)
                .putString(PsnTokenProvider.KEY_PSN_ACCOUNT_ID_B64, "AQAAAAAAAAA=")
                .commit();

        AtomicReference<Request> capturedReq = new AtomicReference<>();
        OkHttpClient mockHttp = new OkHttpClient.Builder()
                .addInterceptor(chain ->
                {
                    Request req = chain.request();
                    capturedReq.set(req);
                    return jsonResponse(req, 200, "{"
                            + "\"clients\":[{"
                            + "  \"duid\":\"0000000700410080deadbeef\","
                            + "  \"device\":{\"name\":\"My PS5\",\"enabledFeatures\":[\"remotePlay\"]}"
                            + "}]"
                            + "}");
                })
                .build();

        PsnTokenProvider provider = new PsnTokenProvider(context, prefs, mockHttp);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<PsnTokenProvider.PsnConsoleDevice>> listRef = new AtomicReference<>();
        AtomicReference<String> errRef = new AtomicReference<>();

        provider.fetchPsnConsolesAsync(new PsnTokenProvider.PsnConsolesListener()
        {
            @Override
            public void onPsnConsolesLoaded(List<PsnTokenProvider.PsnConsoleDevice> consoles)
            {
                listRef.set(consoles);
                latch.countDown();
            }

            @Override
            public void onPsnConsolesError(String error)
            {
                errRef.set(error);
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 5000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline)
        {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(15);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertNull("Unexpected error: " + errRef.get(), errRef.get());
        assertNotNull(capturedReq.get());
        assertEquals(PsnTokenProvider.CLOUD_CLIENTS_URL, capturedReq.get().url().toString());
        assertEquals("Bearer live-token", capturedReq.get().header("Authorization"));
        assertEquals("jp", capturedReq.get().header("Accept-Language"));

        List<PsnTokenProvider.PsnConsoleDevice> consoles = listRef.get();
        assertNotNull(consoles);
        assertEquals(1, consoles.size());
        assertEquals("My PS5", consoles.get(0).name);
        assertTrue(consoles.get(0).remotePlayEnabled);
    }

    private static Response jsonResponse(Request req, int code, String body)
    {
        return new Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(code == 200 ? "OK" : "Error")
                .body(ResponseBody.create(body, JSON_TYPE))
                .build();
    }

    private static String readRequestBody(Request req) throws IOException
    {
        if (req.body() == null) return "";
        Buffer buf = new Buffer();
        req.body().writeTo(buf);
        return buf.readString(StandardCharsets.UTF_8);
    }
}
