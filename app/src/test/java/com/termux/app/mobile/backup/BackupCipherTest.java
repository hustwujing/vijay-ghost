package com.termux.app.mobile.backup;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;

public class BackupCipherTest {
    @Test public void encryptsAndRandomizesEveryExport() throws Exception {
        byte[] plain = "private configuration".getBytes("UTF-8");
        char[] pass = "long test passphrase".toCharArray();
        byte[] one = BackupCipher.encrypt(plain, pass);
        byte[] two = BackupCipher.encrypt(plain, pass);
        assertFalse(Arrays.equals(one, two));
        assertFalse(new String(one, "ISO-8859-1").contains("private configuration"));
        assertArrayEquals(plain, BackupCipher.decrypt(one, pass));
    }
    @Test public void rejectsWrongPasswordTamperingTruncationAndUnboundedWork() throws Exception {
        char[] pass = "long test passphrase".toCharArray();
        byte[] data = BackupCipher.encrypt(new byte[]{1,2,3}, pass);
        rejected(data, "wrong password".toCharArray());
        byte[] tampered = data.clone(); tampered[tampered.length-1] ^= 1; rejected(tampered, pass);
        rejected(Arrays.copyOf(data, 20), pass);
        tampered = data.clone(); Arrays.fill(tampered, 8, 12, (byte)127); rejected(tampered, pass);
        rejected(new byte[BackupCipher.MAX_FILE_BYTES+1], pass);
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsShortPassphrase() throws Exception {
        BackupCipher.encrypt(new byte[]{1}, "short".toCharArray());
    }
    @Test public void fallbackMatchesPublishedSha256Vector() throws Exception {
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(BackupCipher.pbkdf2Sha256("password".toCharArray(), "salt".getBytes("UTF-8"), 1)));
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            hex(BackupCipher.pbkdf2Sha256("password".toCharArray(), "salt".getBytes("UTF-8"), 2)));
    }
    @Test public void fallbackMatchesJceForUnicodeAndHmacKeyLengthBoundaries() throws Exception {
        String[] values = {"a", repeat('a',64), repeat('a',65), repeat('a',129), "迁移口令🔐é0123456789"};
        byte[] salt = new byte[]{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15};
        for (String value : values) for (int iterations : new int[]{1,2,4096}) {
            char[] pass = value.toCharArray(); char[] original = pass.clone();
            javax.crypto.spec.PBEKeySpec spec = new javax.crypto.spec.PBEKeySpec(pass,salt,iterations,256);
            try {
                byte[] expected = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
                assertArrayEquals(expected,BackupCipher.pbkdf2Sha256(pass,salt,iterations));
                assertArrayEquals(original,pass);
            } finally { spec.clearPassword(); }
        }
    }
    @Test public void fallbackDecryptsCurrentEnvelopeWithoutChangingFormat() throws Exception {
        char[] pass="迁移口令🔐é0123456789".toCharArray();
        byte[] encrypted=BackupCipher.encrypt(new byte[]{11,22,33},pass);
        int iterations=java.nio.ByteBuffer.wrap(encrypted).getInt(8);
        byte[] key=BackupCipher.pbkdf2Sha256(pass,Arrays.copyOfRange(encrypted,12,28),iterations);
        try {
            javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
                new javax.crypto.spec.GCMParameterSpec(128,Arrays.copyOfRange(encrypted,28,40)));
            cipher.updateAAD(Arrays.copyOf(encrypted,40));
            assertArrayEquals(new byte[]{11,22,33},cipher.doFinal(Arrays.copyOfRange(encrypted,40,encrypted.length)));
        } finally { Arrays.fill(key,(byte)0); }
    }
    private static String repeat(char value,int count){char[] chars=new char[count];Arrays.fill(chars,value);return new String(chars);}
    private static String hex(byte[] bytes){StringBuilder text=new StringBuilder();for(byte value:bytes)text.append(String.format("%02x",value&255));return text.toString();}
    private void rejected(byte[] data, char[] pass) throws Exception {
        try { BackupCipher.decrypt(data, pass); fail("Unsafe backup accepted"); }
        catch (java.security.GeneralSecurityException | IllegalArgumentException expected) { }
    }
}
