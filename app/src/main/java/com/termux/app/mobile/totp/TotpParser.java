package com.termux.app.mobile.totp;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class TotpParser {

    private TotpParser() {}

    public static TotpConfiguration parse(String input) {
        return parse(input, false);
    }

    public static TotpConfiguration parseImport(String input) {
        return parse(input, true);
    }

    private static TotpConfiguration parse(String input, boolean strict) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("TOTP secret is required");
        }
        String value = input.trim();
        if (!value.regionMatches(true, 0, "otpauth://", 0, "otpauth://".length())) {
            return configuration("", value, 6, 30, "SHA1", strict);
        }

        URI uri;
        try {
            uri = URI.create(value);
        } catch (RuntimeException invalidUri) {
            throw new IllegalArgumentException("Invalid otpauth URI", invalidUri);
        }
        if (!"otpauth".equalsIgnoreCase(uri.getScheme()) || !"totp".equalsIgnoreCase(uri.getHost())) {
            throw new IllegalArgumentException("Only otpauth TOTP URIs are supported");
        }
        if (strict && (uri.getUserInfo() != null || uri.getFragment() != null || uri.getPort() != -1))
            throw new IllegalArgumentException("Invalid TOTP URI");
        Map<String, String> query = parseQuery(uri.getRawQuery(), strict);
        String secret = query.get("secret");
        if (secret == null || secret.trim().isEmpty()) {
            throw new IllegalArgumentException("otpauth URI does not contain a secret");
        }
        String rawPath = uri.getRawPath();
        String label = rawPath == null ? "" : decode(rawPath.replaceFirst("^/", ""));
        int digits = parseInteger(query.get("digits"), 6, "digits");
        int period = parseInteger(query.get("period"), 30, "period");
        return configuration(label, secret, digits, period, query.getOrDefault("algorithm", "SHA1"), strict);
    }

    private static TotpConfiguration configuration(String label, String secret, int digits,
                                                    int period, String algorithm, boolean strict) {
        if (digits != 6 && digits != 8) {
            throw new IllegalArgumentException("TOTP digits must be 6 or 8");
        }
        if (period <= 0 || period > 300) {
            throw new IllegalArgumentException("TOTP period must be between 1 and 300 seconds");
        }
        String macAlgorithm;
        switch (algorithm.toUpperCase(Locale.ROOT).replace("HMAC", "")) {
            case "SHA1": macAlgorithm = "HmacSHA1"; break;
            case "SHA256": macAlgorithm = "HmacSHA256"; break;
            case "SHA512": macAlgorithm = "HmacSHA512"; break;
            default: throw new IllegalArgumentException("Unsupported TOTP algorithm");
        }
        TotpConfiguration config = new TotpConfiguration(label, decodeBase32(secret), digits, period, macAlgorithm);
        if (strict) {
            String raw = secret.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            String canonical = TotpExport.secret(config);
            if (canonical.length() < 16 || !canonical.equals(raw.replaceFirst("=+$", "")) ||
                (raw.contains("=") && (raw.length() % 8 != 0 || raw.length() - canonical.length() > 6)))
                throw new IllegalArgumentException("Invalid TOTP key");
        }
        return config;
    }

    private static int parseInteger(String value, int defaultValue, String fieldName) {
        if (value == null || value.isEmpty()) return defaultValue;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid TOTP " + fieldName, invalid);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery, boolean strict) {
        Map<String, String> values = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return values;
        for (String pair : rawQuery.split("&")) {
            String[] parts = pair.split("=", 2);
            String name = decode(parts[0]).toLowerCase(Locale.ROOT);
            if (strict && values.containsKey(name)) throw new IllegalArgumentException("Duplicate parameter");
            values.put(name, parts.length == 2 ? decode(parts[1]) : "");
        }
        return values;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IllegalStateException("UTF-8 is unavailable", impossible);
        }
    }

    static byte[] decodeBase32(String encoded) {
        String normalized = encoded.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z2-7]+=*") || normalized.indexOf('=') >= 0 &&
            !normalized.substring(normalized.indexOf('=')).matches("=+")) {
            throw new IllegalArgumentException("TOTP secret is not valid Base32");
        }
        normalized = normalized.replaceFirst("=+$", "");
        byte[] output = new byte[normalized.length() * 5 / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int outputIndex = 0;
        for (int index = 0; index < normalized.length(); index++) {
            char character = normalized.charAt(index);
            int value = character >= 'A' && character <= 'Z' ? character - 'A' : character - '2' + 26;
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                output[outputIndex++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xff);
                bitsLeft -= 8;
            }
        }
        if (output.length == 0) throw new IllegalArgumentException("TOTP secret is empty");
        return output;
    }
}
