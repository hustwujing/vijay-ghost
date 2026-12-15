package com.termux.app.mobile.credential;

public interface RelayCredentialStore {
    void put(String account, char[] password);
    char[] get(String account);
    void delete(String account);
}
