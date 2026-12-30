package com.limelight.security;

import java.io.IOException;
import java.security.GeneralSecurityException;

/**
 * Seals small credential blobs for storage at rest.
 *
 * <p>The production implementation ({@link KeystoreSecretVault}) uses an
 * Android Keystore AES-256-GCM key that never leaves the TEE/StrongBox-backed
 * keystore; ciphertext is self-describing so callers can detect sealed data.
 */
public interface SecretVault {
    /**
     * Encrypts {@code plaintext} and returns a self-describing blob (magic,
     * per-seal random IV, AES-GCM ciphertext + tag).
     */
    byte[] seal(byte[] plaintext) throws GeneralSecurityException, IOException;

    /**
     * Authenticates and decrypts a blob previously produced by {@link #seal}.
     *
     * @throws GeneralSecurityException when the blob is malformed, tampered,
     *         or was sealed with another key
     */
    byte[] open(byte[] sealed) throws GeneralSecurityException, IOException;
}
