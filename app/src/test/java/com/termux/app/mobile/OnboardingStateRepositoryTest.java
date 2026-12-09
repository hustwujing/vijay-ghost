package com.termux.app.mobile;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class OnboardingStateRepositoryTest {

    @Test
    public void freshStorageLoadsWelcomeState() {
        OnboardingStateRepository repository = new OnboardingStateRepository(new MemoryStorage());

        OnboardingState state = repository.load();

        Assert.assertEquals(OnboardingState.Step.WELCOME, state.getStep());
        Assert.assertEquals("", state.getAccount());
        Assert.assertEquals(0, state.getRelayPort());
        Assert.assertFalse(repository.isComplete());
    }

    @Test
    public void partiallyConfiguredStateRoundTripsWithoutBecomingComplete() {
        OnboardingStateRepository repository = new OnboardingStateRepository(new MemoryStorage());
        OnboardingState partial = new OnboardingState(
            OnboardingState.Step.RELAY,
            "wujing03",
            22022,
            true,
            false
        );

        repository.save(partial);

        Assert.assertEquals(partial, repository.load());
        Assert.assertFalse(repository.isComplete());
    }

    @Test
    public void completedStateIsCompleteOnlyWhenAllRequirementsArePresent() {
        OnboardingStateRepository repository = new OnboardingStateRepository(new MemoryStorage());
        OnboardingState complete = new OnboardingState(
            OnboardingState.Step.COMPLETE,
            "wujing03",
            22022,
            true,
            true
        );

        repository.save(complete);

        Assert.assertTrue(repository.isComplete());
    }

    @Test
    public void completedStateMayWaitForDynamicPortAllocation() {
        OnboardingState state = new OnboardingState(
            OnboardingState.Step.COMPLETE, "wujing03", 0, true, true);

        Assert.assertTrue(state.isComplete());
    }

    @Test
    public void requestsAutomaticRuntimeProvisioningAfterTotp() {
        OnboardingState enrolled = new OnboardingState(
            OnboardingState.Step.RELAY, "wujing03", 0, true, false);

        Assert.assertTrue(enrolled.needsRuntimeProvisioning());
        Assert.assertFalse(OnboardingState.welcome().needsRuntimeProvisioning());
        Assert.assertFalse(new OnboardingState(
            OnboardingState.Step.COMPLETE, "wujing03", 0, true, true).needsRuntimeProvisioning());
    }

    @Test
    public void corruptStorageFallsBackToSafeWelcomeState() {
        MemoryStorage storage = new MemoryStorage();
        storage.putString("step", "NOT_A_STEP");
        storage.putString("account", "wujing03");
        storage.putInt("relay_port", -4);
        storage.putBoolean("totp_configured", true);
        storage.putBoolean("runtime_provisioned", true);

        OnboardingState state = new OnboardingStateRepository(storage).load();

        Assert.assertEquals(OnboardingState.Step.WELCOME, state.getStep());
        Assert.assertEquals("", state.getAccount());
        Assert.assertEquals(0, state.getRelayPort());
        Assert.assertFalse(state.isTotpConfigured());
        Assert.assertFalse(state.isRuntimeProvisioned());
    }

    private static final class MemoryStorage implements OnboardingStateRepository.Storage {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public String getString(String key, String defaultValue) {
            Object value = values.get(key);
            return value instanceof String ? (String) value : defaultValue;
        }

        @Override
        public int getInt(String key, int defaultValue) {
            Object value = values.get(key);
            return value instanceof Integer ? (Integer) value : defaultValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defaultValue) {
            Object value = values.get(key);
            return value instanceof Boolean ? (Boolean) value : defaultValue;
        }

        @Override
        public void putString(String key, String value) {
            values.put(key, value);
        }

        @Override
        public void putInt(String key, int value) {
            values.put(key, value);
        }

        @Override
        public void putBoolean(String key, boolean value) {
            values.put(key, value);
        }
    }
}
