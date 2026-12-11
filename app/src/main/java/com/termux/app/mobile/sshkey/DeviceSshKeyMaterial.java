package com.termux.app.mobile.sshkey;

import com.termux.app.mobile.runtime.AuthorizedSshKey;

import java.nio.charset.StandardCharsets;

public final class DeviceSshKeyMaterial {

    private static final int MAX_PRIVATE_KEY_BYTES = 131072;
    private final byte[] privateKey;
    private final String publicKey;

    public DeviceSshKeyMaterial(byte[] privateKey, String publicKey) {
        if (privateKey == null || privateKey.length == 0 || privateKey.length > MAX_PRIVATE_KEY_BYTES) {
            throw new IllegalArgumentException("Invalid SSH private key size");
        }
        String privateText = new String(privateKey, StandardCharsets.US_ASCII);
        if (!privateText.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n") ||
            !privateText.contains("\n-----END OPENSSH PRIVATE KEY-----")) {
            throw new IllegalArgumentException("Invalid OpenSSH private key");
        }
        String normalizedPublicKey = AuthorizedSshKey.normalize(publicKey);
        if (!normalizedPublicKey.startsWith("ssh-ed25519 ")) {
            throw new IllegalArgumentException("Device SSH key must be ED25519");
        }
        this.privateKey = privateKey.clone();
        this.publicKey = normalizedPublicKey;
    }

    public byte[] getPrivateKey() { return privateKey.clone(); }
    public String getPublicKey() { return publicKey; }
}
