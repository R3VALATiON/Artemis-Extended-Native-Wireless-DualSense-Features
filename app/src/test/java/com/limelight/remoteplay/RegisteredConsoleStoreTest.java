package com.limelight.remoteplay;

import android.content.Context;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;

import com.limelight.TestLogSuppressor;
import com.limelight.remoteplay.RegisteredConsoleStore.RegisteredConsole;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

@Config(sdk = {33}, shadows = {com.limelight.shadows.ShadowMoonBridge.class, com.limelight.shadows.ShadowGameManager.class})
@RunWith(RobolectricTestRunner.class)
public class RegisteredConsoleStoreTest {

    private Context ctx;
    private RegisteredConsoleStore store;

    @BeforeClass
    public static void suppressLogs() {
        TestLogSuppressor.install();
    }

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        store = new RegisteredConsoleStore(ctx);
        store.clear();
    }

    @Test
    public void saveAndRetrieve_persistsAcrossStoreInstances() {
        RegisteredConsole ps5 = new RegisteredConsole(
                null,
                "Living Room PS5",
                "192.168.1.42",
                "aa-bb-cc-dd-ee-ff",
                LocalRegistClient.TARGET_PS5,
                "0123456789ABCDEF",
                "AAAAAAAAAAAAAAAAAAAAAA==",
                2,
                "AQIDBAUGBwg=",
                1700000000000L);

        store.save(ps5);

        RegisteredConsoleStore reloaded = new RegisteredConsoleStore(ctx);
        List<RegisteredConsole> all = reloaded.getAll();
        assertEquals(1, all.size());

        RegisteredConsole found = all.get(0);
        assertEquals("AA:BB:CC:DD:EE:FF", found.id);
        assertEquals("AA:BB:CC:DD:EE:FF", found.serverMac);
        assertEquals("Living Room PS5", found.nickname);
        assertEquals("192.168.1.42", found.hostAddress);
        assertEquals("0123456789abcdef", found.registKeyHex);
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA==", found.rpKeyBase64);
        assertEquals(2, found.rpKeyType);
        assertEquals("AQIDBAUGBwg=", found.psnAccountIdBase64);
        assertTrue(found.isPs5());

        assertNotNull(reloaded.findByAddress("192.168.1.42"));
        assertNotNull(reloaded.findByMac("aabbccddeeff"));
        assertNotNull(reloaded.findByMac("aa:bb:cc:dd:ee:ff"));
    }

    @Test
    public void save_updatesExistingByMacWhenIpChanges() {
        RegisteredConsole initial = new RegisteredConsole(
                null, "My PS5", "192.168.1.10", "11:22:33:44:55:66",
                LocalRegistClient.TARGET_PS5, "aaaa", "bbbb", 1, "AQIDBAUGBwg=", 1000L);
        RegisteredConsole updated = new RegisteredConsole(
                null, "My PS5 Renamed", "192.168.1.99", "112233445566",
                LocalRegistClient.TARGET_PS5, "cccc", "dddd", 2, "AQIDBAUGBwg=", 2000L);

        store.save(initial);
        store.save(updated);

        List<RegisteredConsole> all = store.getAll();
        assertEquals(1, all.size());
        assertEquals("192.168.1.99", all.get(0).hostAddress);
        assertEquals("My PS5 Renamed", all.get(0).nickname);
        assertNull(store.findByAddress("192.168.1.10"));
        assertNotNull(store.findByAddress("192.168.1.99"));
    }

    @Test
    public void fallbackIdUsesHostWhenMacAbsent_andSupportsRemoveAndClear() {
        RegisteredConsole ps4 = new RegisteredConsole(
                null, "Bedroom PS4", "10.0.0.25", "",
                LocalRegistClient.TARGET_PS4_GE_8, "deadbeef", "BBBB", 1, "AQIDBAUGBwg=", 100L);
        RegisteredConsole ps5 = new RegisteredConsole(
                null, "Den PS5", "10.0.0.26", "AA:11:BB:22:CC:33",
                LocalRegistClient.TARGET_PS5, "cafebabe", "CCCC", 2, "AQIDBAUGBwg=", 200L);

        store.save(ps4);
        store.save(ps5);

        List<RegisteredConsole> ordered = store.getAll();
        assertEquals(2, ordered.size());
        // Most recently registered comes first
        assertEquals("Den PS5", ordered.get(0).nickname);
        assertEquals("10.0.0.25", ordered.get(1).id);
        assertFalse(ordered.get(1).isPs5());

        store.remove("10.0.0.25");
        assertEquals(1, store.getAll().size());
        assertNull(store.findByAddress("10.0.0.25"));

        store.clear();
        assertTrue(store.getAll().isEmpty());
    }

    @Test
    public void localRegistClient_inputValidationRejectsBadArguments() {
        // Empty host
        assertEquals("Please enter your PlayStation's IP address.",
                invokeRegisterAndCaptureError("   ", LocalRegistClient.TARGET_PS5, "AQIDBAUGBwg=", "12345678"));

        // Invalid Base64 / wrong decoded byte length (not 8 bytes)
        String badB64Err = invokeRegisterAndCaptureError(
                "192.168.1.50", LocalRegistClient.TARGET_PS5, "AAAA", "12345678");
        assertNotNull(badB64Err);
        assertTrue(badB64Err.contains("Account ID"));

        assertNull(LocalRegistClient.decodePsnAccountId(null));
        assertNull(LocalRegistClient.decodePsnAccountId("not!valid!base64!"));
        assertNull(LocalRegistClient.decodePsnAccountId("AQIDBA==")); // 4 bytes
        assertEquals(8, LocalRegistClient.decodePsnAccountId("AQIDBAUGBwg=").length);

        // Invalid PIN (wrong length / non-numeric)
        String badPinLen = invokeRegisterAndCaptureError(
                "192.168.1.50", LocalRegistClient.TARGET_PS5, "AQIDBAUGBwg=", "1234567");
        assertNotNull(badPinLen);
        assertTrue(badPinLen.contains("8 numeric digits"));

        String badPinChars = invokeRegisterAndCaptureError(
                "192.168.1.50", LocalRegistClient.TARGET_PS5, "AQIDBAUGBwg=", "1234abcd");
        assertNotNull(badPinChars);
        assertTrue(badPinChars.contains("8 numeric digits"));

        assertEquals(0, LocalRegistClient.parsePin8Digits("00000000"));
        assertEquals(13374201, LocalRegistClient.parsePin8Digits("13374201"));
        assertEquals(-1, LocalRegistClient.parsePin8Digits("123456789"));
        assertEquals(-1, LocalRegistClient.parsePin8Digits("-1234567"));
    }

    @Test
    public void localRegistClient_mapsSonyReasonCodesAndNetworkErrors() {
        String pinErr = LocalRegistClient.mapSonyReasonToUserMessage("HTTP 403 (RP-Application-Reason: 80108bff)");
        assertTrue(pinErr.toLowerCase().contains("pin"));
        assertTrue(pinErr.toLowerCase().contains("link device"));

        String busyErr = LocalRegistClient.mapSonyReasonToUserMessage("HTTP 403 (RP-Application-Reason: 80108b10)");
        assertTrue(busyErr.toLowerCase().contains("busy") || busyErr.toLowerCase().contains("already"));

        String accountErr = LocalRegistClient.mapSonyReasonToUserMessage("HTTP 403 (RP-Application-Reason: 80108b02)");
        assertTrue(accountErr.toLowerCase().contains("account id"));

        String versionErr = LocalRegistClient.mapSonyReasonToUserMessage("HTTP 403 (RP-Application-Reason: 80108b11)");
        assertTrue(versionErr.toLowerCase().contains("version"));

        String refusedErr = LocalRegistClient.mapSonyReasonToUserMessage("Connection refused on 192.168.1.10:9295");
        assertTrue(refusedErr.toLowerCase().contains("refused"));
        assertTrue(refusedErr.toLowerCase().contains("link device"));

        String timeoutErr = LocalRegistClient.mapSonyReasonToUserMessage("Connection timed out to 192.168.1.10:9295");
        assertTrue(timeoutErr.toLowerCase().contains("timed out"));
    }

    private String invokeRegisterAndCaptureError(String host, int target, String accountIdB64, String pin) {
        AtomicReference<String> errorRef = new AtomicReference<>();
        LocalRegistClient.registerAsync(host, target, accountIdB64, pin, new LocalRegistClient.Callback() {
            @Override
            public void onSuccess(LocalRegistClient.RegistResult result) {
                fail("Expected validation error, got success");
            }

            @Override
            public void onError(String message) {
                errorRef.set(message);
            }
        });
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return errorRef.get();
    }
}
