package com.limelight.security;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Android Keystore backed AES-256-GCM vault.
 *
 * <p>One non-exportable key ({@value #KEY_ALIAS}) lives in {@code AndroidKeyStore}
 * and is used only for encrypt/decrypt. Every {@link #seal} call uses a fresh
 * 12-byte random IV (required for GCM) and the 128-bit authentication tag is
 * stored with the ciphertext. The blob format is:
 *
 * <pre>
 *   magic "ARTVLT1\0" (8 bytes) | IV (12 bytes) | ciphertext (plaintext length) | tag (16 bytes)
 * </pre>
 *
 * <p>The constructor taking a {@link KeyProvider} exists so unit tests can run
 * the same format and cipher logic against a software AES key; production code
 * uses the no-arg constructor, which reads/creates the Android Keystore key.
 */
public final class KeystoreSecretVault implements SecretVault {

    /** Supplies the AES key used for sealing; overridable for JVM tests. */
    public interface KeyProvider {
        SecretKey getOrCreateKey() throws GeneralSecurityException, IOException;
    }

    private static final String KEYSTORE = "AndroidKeyStore";
    static final String KEY_ALIAS = "artemis_credential_vault_v1";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final byte[] MAGIC = {'A', 'R', 'T', 'V', 'L', 'T', '1', 0};

    private final KeyProvider keyProvider;
    private final SecureRandom random = new SecureRandom();

    /** Production vault backed by a non-exportable Android Keystore key. */
    public KeystoreSecretVault() {
        this(new AndroidKeyStoreKeyProvider());
    }

    /** Test seam: seal/open with a caller supplied AES key. */
    public KeystoreSecretVault(KeyProvider keyProvider) {
        if (keyProvider == null) {
            throw new IllegalArgumentException("keyProvider == null");
        }
        this.keyProvider = keyProvider;
    }

    /**
     * True when {@code data} starts with the vault magic and is long enough to
     * contain a full IV and authentication tag. Plaintext PKCS#8 keys do not
     * match this prefix.
     */
    public static boolean isSealed(byte[] data) {
        if (data == null || data.length < MAGIC.length + IV_BYTES + TAG_BYTES) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    @Override
    public byte[] seal(byte[] plaintext) throws GeneralSecurityException, IOException {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext == null");
        }
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey(), new GCMParameterSpec(TAG_BITS, iv));
        byte[] ciphertext = cipher.doFinal(plaintext);

        byte[] out = new byte[MAGIC.length + IV_BYTES + ciphertext.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        System.arraycopy(iv, 0, out, MAGIC.length, IV_BYTES);
        System.arraycopy(ciphertext, 0, out, MAGIC.length + IV_BYTES, ciphertext.length);
        return out;
    }

    @Override
    public byte[] open(byte[] sealed) throws GeneralSecurityException, IOException {
        if (!isSealed(sealed)) {
            throw new GeneralSecurityException("Not a sealed credential blob");
        }
        byte[] iv = Arrays.copyOfRange(sealed, MAGIC.length, MAGIC.length + IV_BYTES);
        byte[] ciphertext = Arrays.copyOfRange(sealed, MAGIC.length + IV_BYTES, sealed.length);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, keyProvider.getOrCreateKey(), new GCMParameterSpec(TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    /**
     * Gets the vault key from Android Keystore or creates it on first use. The
     * key is purpose-limited to AES/GCM encrypt+decrypt with randomized IVs and
     * is not user-authenticated, so background Remote Play and pairing flows
     * keep working after a reboot.
     */
    private static final class AndroidKeyStoreKeyProvider implements KeyProvider {
        @Override
        public synchronized SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                Key existing = keyStore.getKey(KEY_ALIAS, null);
                if (existing instanceof SecretKey) {
                    return (SecretKey) existing;
                }
            }

            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build();
            generator.init(spec);
            return generator.generateKey();
        }
    }
}
