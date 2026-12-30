package com.limelight.security;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * Pure JVM tests for the vault blob format and AES-GCM handling. The
 * AndroidKeyStore-backed key provider is exercised on device; here a software
 * AES key stands in for it through the {@link KeystoreSecretVault.KeyProvider}
 * test seam, so the same encryption code runs unchanged.
 */
public class KeystoreSecretVaultTest {

    private static SecretKey aesKey() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        return generator.generateKey();
    }

    private static KeystoreSecretVault vaultWith(final SecretKey key) {
        return new KeystoreSecretVault(new KeystoreSecretVault.KeyProvider() {
            @Override
            public SecretKey getOrCreateKey() {
                return key;
            }
        });
    }

    @Test
    public void sealAndOpenRoundTripAnRsaSizedKey() throws Exception {
        SecretKey key = aesKey();
        KeystoreSecretVault vault = vaultWith(key);
        byte[] pkcs8Like = new byte[1216];
        new SecureRandom().nextBytes(pkcs8Like);

        byte[] sealed = vault.seal(pkcs8Like);

        assertTrue(KeystoreSecretVault.isSealed(sealed));
        assertFalse(Arrays.equals(pkcs8Like, sealed));
        // magic + IV + ciphertext + tag overhead
        assertTrue(sealed.length > pkcs8Like.length + 30);
        assertArrayEquals(pkcs8Like, vault.open(sealed));
    }

    @Test
    public void sealUsesAFreshRandomIvEveryTime() throws Exception {
        KeystoreSecretVault vault = vaultWith(aesKey());
        byte[] plaintext = "same secret twice".getBytes("UTF-8");

        byte[] first = vault.seal(plaintext);
        byte[] second = vault.seal(plaintext);

        assertFalse(Arrays.equals(first, second));
        assertFalse(Arrays.equals(Arrays.copyOfRange(first, 8, 20), Arrays.copyOfRange(second, 8, 20)));
        assertArrayEquals(plaintext, vault.open(first));
        assertArrayEquals(plaintext, vault.open(second));
    }

    @Test
    public void tamperedCiphertextOrTagIsRejected() throws Exception {
        KeystoreSecretVault vault = vaultWith(aesKey());
        byte[] sealed = vault.seal("credential".getBytes("UTF-8"));

        byte[] modifiedTag = sealed.clone();
        modifiedTag[modifiedTag.length - 1] ^= 0x01;
        assertOpenFails(vault, modifiedTag);

        byte[] modifiedBody = sealed.clone();
        modifiedBody[sealed.length - 20] ^= 0x40;
        assertOpenFails(vault, modifiedBody);

        byte[] modifiedIv = sealed.clone();
        modifiedIv[8] ^= 0x80;
        assertOpenFails(vault, modifiedIv);
    }

    @Test
    public void aDifferentKeyCannotOpenTheBlob() throws Exception {
        byte[] sealed = vaultWith(aesKey()).seal("credential".getBytes("UTF-8"));
        assertOpenFails(vaultWith(aesKey()), sealed);
    }

    @Test
    public void plaintextPkcs8IsNotMistakenForASealedBlob() throws Exception {
        byte[] pkcs8 = new byte[1216];
        pkcs8[0] = 0x30; // DER SEQUENCE, as every PKCS#8 PrivateKeyInfo starts
        assertFalse(KeystoreSecretVault.isSealed(pkcs8));
        assertFalse(KeystoreSecretVault.isSealed(new byte[0]));
        assertFalse(KeystoreSecretVault.isSealed(null));
        assertOpenFails(vaultWith(aesKey()), pkcs8);
    }

    @Test
    public void magicPrefixAloneIsNotSealedAndTruncationFailsAuthentication() throws Exception {
        KeystoreSecretVault vault = vaultWith(aesKey());
        byte[] good = vault.seal("a longer credential payload".getBytes("UTF-8"));
        // A prefix shorter than magic + IV + tag can never be a sealed blob.
        assertFalse(KeystoreSecretVault.isSealed(Arrays.copyOf(good, 8)));
        assertFalse(KeystoreSecretVault.isSealed(Arrays.copyOf(good, 20)));
        assertFalse(KeystoreSecretVault.isSealed(Arrays.copyOf(good, 35)));
        assertTrue(KeystoreSecretVault.isSealed(good));
        // A truncated blob still carries the magic but fails GCM authentication.
        assertOpenFails(vault, Arrays.copyOf(good, good.length - 1));
    }

    @Test
    public void getOrCreateKeyIsAskedForEachOperationSoKeyRotationApplies() throws Exception {
        final int[] calls = {0};
        final SecretKey first = aesKey();
        final SecretKey second = aesKey();
        KeystoreSecretVault vault = new KeystoreSecretVault(new KeystoreSecretVault.KeyProvider() {
            @Override
            public SecretKey getOrCreateKey() {
                return calls[0]++ == 0 ? first : second;
            }
        });
        byte[] sealed = vault.seal("hello".getBytes("UTF-8"));
        assertNotNull(sealed);
        assertOpenFails(vault, sealed); // second call returned the other key
        assertEqualsInt(2, calls[0]);
    }

    private static void assertOpenFails(KeystoreSecretVault vault, byte[] blob) {
        try {
            vault.open(blob);
            fail("open() should have rejected the blob");
        } catch (GeneralSecurityException expected) {
            // authentication failure or malformed blob
        } catch (Exception other) {
            fail("unexpected exception type: " + other);
        }
    }

    private static void assertEqualsInt(int expected, int actual) {
        assertTrue("expected " + expected + " but was " + actual, expected == actual);
    }
}
