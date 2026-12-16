package com.termux.app.mobile.backup;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Binary version 1: magic, version, iterations, salt, nonce, authenticated ciphertext. */
public final class BackupCipher {
    public static final int MAX_FILE_BYTES = 1024 * 1024;
    private static final int HEADER = 40, ITERATIONS = 210000, MAGIC = 0x4d52424b;
    private BackupCipher() { }
    public static byte[] encrypt(byte[] plaintext, char[] password) throws GeneralSecurityException {
        password(password);
        if (plaintext.length > MAX_FILE_BYTES - HEADER - 16) throw new IllegalArgumentException("Backup too large");
        byte[] salt = new byte[16], nonce = new byte[12];
        SecureRandom random = new SecureRandom(); random.nextBytes(salt); random.nextBytes(nonce);
        byte[] header = ByteBuffer.allocate(HEADER).putInt(MAGIC).putInt(1).putInt(ITERATIONS).put(salt).put(nonce).array();
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, plaintext, password, salt, nonce, ITERATIONS, header);
        return ByteBuffer.allocate(HEADER + encrypted.length).put(header).put(encrypted).array();
    }
    public static byte[] decrypt(byte[] envelope, char[] password) throws GeneralSecurityException {
        password(password);
        if (envelope.length < HEADER + 16 || envelope.length > MAX_FILE_BYTES) throw new IllegalArgumentException("Invalid backup size");
        ByteBuffer in = ByteBuffer.wrap(envelope);
        if (in.getInt() != MAGIC || in.getInt() != 1) throw new IllegalArgumentException("Unsupported backup");
        int iterations = in.getInt();
        if (iterations < 100000 || iterations > 600000) throw new IllegalArgumentException("Invalid backup parameters");
        byte[] salt = new byte[16], nonce = new byte[12]; in.get(salt); in.get(nonce);
        return crypt(Cipher.DECRYPT_MODE, Arrays.copyOfRange(envelope, HEADER, envelope.length), password,
            salt, nonce, iterations, Arrays.copyOf(envelope, HEADER));
    }
    private static void password(char[] password) {
        if (password == null || password.length < 10 || password.length > 1024) throw new IllegalArgumentException("Passphrase must contain 10–1024 characters");
    }
    private static byte[] crypt(int mode, byte[] input, char[] password, byte[] salt, byte[] nonce,
                                int iterations, byte[] header) throws GeneralSecurityException {
        byte[] key = null;
        try {
            key = deriveKey(password, salt, iterations);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(header);
            return cipher.doFinal(input);
        } finally { if (key != null) Arrays.fill(key, (byte)0); }
    }
    private static byte[] deriveKey(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        SecretKeyFactory factory;
        try {
            factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        } catch (NoSuchAlgorithmException unavailable) {
            // Android 7 lacks this SecretKeyFactory but supplies HmacSHA256. Never downgrade the KDF.
            return pbkdf2Sha256(password, salt, iterations);
        }
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try { return factory.generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }
    /** RFC 8018 PBKDF2, one SHA-256 block (32 bytes); password encoding matches Android/JCE UTF-8. */
    static byte[] pbkdf2Sha256(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        if (password == null || password.length == 0 || password.length > 1024 || salt == null ||
            salt.length == 0 || salt.length > 1024 || iterations < 1 || iterations > 600000)
            throw new IllegalArgumentException("Invalid KDF parameters");
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] passwordBytes = new byte[encoded.remaining()];
        byte[] block = Arrays.copyOf(salt, salt.length + 4);
        byte[] u = new byte[32], result = new byte[32];
        Mac mac = null;
        boolean success = false;
        try {
            encoded.get(passwordBytes);
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(passwordBytes, "HmacSHA256"));
            block[block.length - 1] = 1; // INT_32_BE(1)
            mac.update(block); mac.doFinal(u, 0);
            System.arraycopy(u, 0, result, 0, result.length);
            for (int round = 1; round < iterations; round++) {
                mac.update(u); mac.doFinal(u, 0);
                for (int i = 0; i < result.length; i++) result[i] ^= u[i];
            }
            success = true;
            return result;
        } finally {
            Arrays.fill(passwordBytes, (byte)0);
            if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte)0);
            Arrays.fill(block, (byte)0); Arrays.fill(u, (byte)0);
            if (!success) Arrays.fill(result, (byte)0);
            // Replace the provider's active MAC key as well as clearing our own intermediate buffers.
            if (mac != null) try { mac.init(new SecretKeySpec(new byte[32], "HmacSHA256")); }
            catch (GeneralSecurityException ignored) { /* provider internals are not application-owned */ }
        }
    }
}
