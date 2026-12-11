package com.termux.app.mobile.sshkey;

public interface DeviceSshKeyStore {
    DeviceSshKeyMaterial get();
    void put(DeviceSshKeyMaterial material);
    void delete();
}
