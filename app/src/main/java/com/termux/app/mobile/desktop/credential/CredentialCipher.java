package com.termux.app.mobile.desktop.credential;

import java.security.GeneralSecurityException;

interface CredentialCipher {
    default void resetKey(DesktopCredentialType type) throws GeneralSecurityException {
        throw new GeneralSecurityException();
    }

    /** Borrows the password for this call only. */
    String encrypt(DesktopCredentialScope scope, char[] password) throws GeneralSecurityException;

    default String encrypt(DesktopCredentialScope scope, char[] password, boolean allowCreation)
            throws GeneralSecurityException {
        return encrypt(scope, password);
    }

    /** Transfers ownership of the returned array to the caller. */
    char[] decrypt(DesktopCredentialScope scope, String ciphertext) throws GeneralSecurityException;
}
