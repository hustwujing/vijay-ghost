package com.termux.app.mobile.enrollment;

import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpParser;


/** Validates user-supplied configuration locally before replacing a binding. */
final class LocalEnrollment {
    private LocalEnrollment() {}

    static TotpConfiguration parse(String account, String input) {
        if (input == null || input.length() > 4096 || !account.matches("[A-Za-z0-9._-]{1,64}"))
            throw new IllegalArgumentException();
        TotpConfiguration config = TotpParser.parseImport(input);
        String label = config.getLabel();
        int issuer = label.indexOf(':');
        String owner = label.substring(issuer + 1).trim();
        if (!owner.isEmpty() && !owner.equalsIgnoreCase(account) &&
            !owner.equalsIgnoreCase(account + "@dashboard") &&
            !owner.equalsIgnoreCase(account + "@op-jumper"))
            throw new IllegalArgumentException();

        return config;
    }
}
