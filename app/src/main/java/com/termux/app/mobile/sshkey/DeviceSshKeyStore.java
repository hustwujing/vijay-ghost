package com.termux.app.mobile.sshkey;

public interface DeviceSshKeyStore {
    DeviceSshKeyMaterial get();
    DeviceSshKeyMaterial getExisting();
    void put(DeviceSshKeyMaterial material);
    void delete();
}
