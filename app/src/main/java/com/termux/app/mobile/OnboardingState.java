package com.termux.app.mobile;

import java.util.Objects;

public final class OnboardingState {

    public enum Step {
        WELCOME,
        TOTP,
        RELAY,
        RUNTIME,
        COMPLETE
    }

    private final Step step;
    private final String account;
    private final int relayPort;
    private final boolean totpConfigured;
    private final boolean runtimeProvisioned;

    public OnboardingState(Step step, String account, int relayPort,
                           boolean totpConfigured, boolean runtimeProvisioned) {
        this.step = Objects.requireNonNull(step, "step");
        this.account = account == null ? "" : account;
        this.relayPort = relayPort;
        this.totpConfigured = totpConfigured;
        this.runtimeProvisioned = runtimeProvisioned;
    }

    public static OnboardingState welcome() {
        return new OnboardingState(Step.WELCOME, "", 0, false, false);
    }

    public Step getStep() {
        return step;
    }

    public String getAccount() {
        return account;
    }

    public int getRelayPort() {
        return relayPort;
    }

    public boolean isTotpConfigured() {
        return totpConfigured;
    }

    public boolean isRuntimeProvisioned() {
        return runtimeProvisioned;
    }

    public boolean isComplete() {
        return step == Step.COMPLETE && !account.trim().isEmpty() &&
            relayPort >= 0 && relayPort <= 65535 && totpConfigured && runtimeProvisioned;
    }

    public boolean needsRuntimeProvisioning() {
        return totpConfigured && !runtimeProvisioned && !account.trim().isEmpty();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof OnboardingState)) return false;
        OnboardingState that = (OnboardingState) other;
        return relayPort == that.relayPort &&
            totpConfigured == that.totpConfigured &&
            runtimeProvisioned == that.runtimeProvisioned &&
            step == that.step &&
            account.equals(that.account);
    }

    @Override
    public int hashCode() {
        return Objects.hash(step, account, relayPort, totpConfigured, runtimeProvisioned);
    }
}
