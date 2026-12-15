package com.termux.app.mobile.totp;

import java.net.URLEncoder;
import java.util.Arrays;

/** Explicit user export; never call from logging or status rendering. */
public final class TotpExport {
    private TotpExport() { }
    public static String secret(TotpConfiguration configuration) {
        byte[] bytes=configuration.getSecret();
        try {
            if(bytes.length==0)throw new IllegalArgumentException("No TOTP key available");
            StringBuilder encoded=new StringBuilder((bytes.length*8+4)/5);
            final String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
            int buffer=0,bits=0;
            for(byte value:bytes){
                buffer=(buffer<<8)|(value&255);bits+=8;
                while(bits>=5){bits-=5;encoded.append(alphabet.charAt((buffer>>bits)&31));}
            }
            if(bits>0)encoded.append(alphabet.charAt((buffer<<(5-bits))&31));
            return encoded.toString();
        } finally {Arrays.fill(bytes,(byte)0);}
    }
    public static String uri(String account,TotpConfiguration configuration) {
        try {
            return "otpauth://totp/"+URLEncoder.encode(account,"UTF-8").replace("+","%20")+
                "?secret="+secret(configuration)+"&algorithm="+configuration.getMacAlgorithm().replaceFirst("^Hmac","")+
                "&digits="+configuration.getDigits()+"&period="+configuration.getPeriodSeconds();
        } catch(java.io.UnsupportedEncodingException impossible){throw new AssertionError("UTF-8 unavailable");}
    }
}
