package com.termux.app.mobile;

import android.content.Context;
import android.content.SharedPreferences;

public final class OnboardingStateRepository {

    private static final String PREFERENCES_NAME = "mobile_relay_onboarding";
    private static final String KEY_STEP = "step";
    private static final String KEY_ACCOUNT = "account";
    private static final String KEY_RELAY_PORT = "relay_port";
    private static final String KEY_TOTP_CONFIGURED = "totp_configured";
    private static final String KEY_RUNTIME_PROVISIONED = "runtime_provisioned";

    public interface Storage {
        String getString(String key, String defaultValue);
        int getInt(String key, int defaultValue);
        boolean getBoolean(String key, boolean defaultValue);
        void putString(String key, String value);
        void putInt(String key, int value);
        void putBoolean(String key, boolean value);
    }

    private final Storage storage;

    public OnboardingStateRepository(Context context) {
        this(new SharedPreferencesStorage(context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)));
    }

    public OnboardingStateRepository(Storage storage) {
        this.storage = storage;
    }

    public OnboardingState load() {
        try {
            OnboardingState.Step step = OnboardingState.Step.valueOf(
                storage.getString(KEY_STEP, OnboardingState.Step.WELCOME.name()));
            String account = storage.getString(KEY_ACCOUNT, "");
            int relayPort = storage.getInt(KEY_RELAY_PORT, 0);
            boolean totpConfigured = storage.getBoolean(KEY_TOTP_CONFIGURED, false);
            boolean runtimeProvisioned = storage.getBoolean(KEY_RUNTIME_PROVISIONED, false);
            if (relayPort < 0 || relayPort > 65535) return OnboardingState.welcome();
            return new OnboardingState(step, account, relayPort, totpConfigured, runtimeProvisioned);
        } catch (RuntimeException invalidStoredState) {
            return OnboardingState.welcome();
        }
    }

    public void save(OnboardingState state) {
        storage.putString(KEY_STEP, state.getStep().name());
        storage.putString(KEY_ACCOUNT, state.getAccount());
        storage.putInt(KEY_RELAY_PORT, state.getRelayPort());
        storage.putBoolean(KEY_TOTP_CONFIGURED, state.isTotpConfigured());
        storage.putBoolean(KEY_RUNTIME_PROVISIONED, state.isRuntimeProvisioned());
    }

    public void setRelayPort(int port) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("回连端口超出范围");
        storage.putInt(KEY_RELAY_PORT, port);
    }

    public boolean isComplete() {
        return load().isComplete();
    }

    private static final class SharedPreferencesStorage implements Storage {
        private final SharedPreferences preferences;

        private SharedPreferencesStorage(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public String getString(String key, String defaultValue) {
            return preferences.getString(key, defaultValue);
        }

        @Override
        public int getInt(String key, int defaultValue) {
            return preferences.getInt(key, defaultValue);
        }

        @Override
        public boolean getBoolean(String key, boolean defaultValue) {
            return preferences.getBoolean(key, defaultValue);
        }

        @Override
        public void putString(String key, String value) {
            preferences.edit().putString(key, value).apply();
        }

        @Override
        public void putInt(String key, int value) {
            preferences.edit().putInt(key, value).apply();
        }

        @Override
        public void putBoolean(String key, boolean value) {
            preferences.edit().putBoolean(key, value).apply();
        }
    }
}
