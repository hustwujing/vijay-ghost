package com.termux.app.mobile.desktop.credential;

import java.security.GeneralSecurityException;

interface CredentialCipher {
    /** Borrows the password for this call only. */
    String encrypt(DesktopCredentialScope scope, char[] password) throws GeneralSecurityException;

    /** Transfers ownership of the returned array to the caller. */
    char[] decrypt(DesktopCredentialScope scope, String ciphertext) throws GeneralSecurityException;
}
