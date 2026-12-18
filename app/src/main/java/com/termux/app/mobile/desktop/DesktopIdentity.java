package com.termux.app.mobile.desktop;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Device consent and knowledge of the connection password are checked independently. */
final class DesktopIdentity {
    static final class Proof {
        final String code;
        final byte[] response;
        Proof(String code,byte[] response) {this.code=code; this.response=response;}
    }

    static Proof sign(String target,String challenge,boolean control,char[] password) throws Exception {
        String[] parts=challenge.split(" ");
        if(parts.length!=2 || !parts[0].matches("[0-9a-f]{64}"))throw new IllegalArgumentException();
        byte[] salt=Base64.decode(parts[1],Base64.NO_WRAP);
        if(salt.length!=16)throw new IllegalArgumentException();
        String alias="vg.desktop."+Base64.encodeToString(digest(target.getBytes(StandardCharsets.UTF_8)),
            Base64.NO_WRAP|Base64.URL_SAFE);
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if(!store.containsAlias(alias)){
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build());
            generator.generateKeyPair();
        }
        byte[] pub=store.getCertificate(alias).getPublicKey().getEncoded();
        byte[] fp=digest(pub);
        String code=String.format(Locale.ROOT,"%02X%02X-%02X%02X",fp[0],fp[1],fp[2],fp[3]);
        String publicKey=Base64.encodeToString(pub,Base64.NO_WRAP);
        byte[] message=("VG-Desktop-v2|"+(control?"control":"view")+"|"+parts[0]+"|"+publicKey)
            .getBytes(StandardCharsets.US_ASCII);
        Signature signer=Signature.getInstance("SHA256withECDSA");
        signer.initSign((PrivateKey)store.getKey(alias,null));
        signer.update(message);
        byte[] proof=passwordProof(password,salt,message);
        byte[] encoded = null;
        try {
            byte[] prefix = (publicKey + " " + Base64.encodeToString(signer.sign(), Base64.NO_WRAP) + " ")
                .getBytes(StandardCharsets.US_ASCII);
            encoded = Base64.encode(proof, Base64.NO_WRAP);
            byte[] response = Arrays.copyOf(prefix, prefix.length + encoded.length + 1);
            System.arraycopy(encoded, 0, response, prefix.length, encoded.length);
            response[response.length - 1] = '\n';
            return new Proof(code, response);
        } finally {
            Arrays.fill(proof, (byte) 0);
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
        }
    }

    static byte[] passwordProof(char[] password,byte[] salt,byte[] message) throws Exception {
        PBEKeySpec spec=new PBEKeySpec(password,salt,600000,256);
        byte[] key=null;
        try {
            key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key,"HmacSHA256"));
            return mac.doFinal(message);
        } finally {
            spec.clearPassword();
            if(key!=null)Arrays.fill(key,(byte)0);
        }
    }

    private static byte[] digest(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }
}
