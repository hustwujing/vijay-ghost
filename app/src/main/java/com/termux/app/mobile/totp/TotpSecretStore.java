package com.termux.app.mobile.totp;

public interface TotpSecretStore {
    void put(String account, TotpConfiguration configuration);
    TotpConfiguration get(String account);
    void delete(String account);
}
