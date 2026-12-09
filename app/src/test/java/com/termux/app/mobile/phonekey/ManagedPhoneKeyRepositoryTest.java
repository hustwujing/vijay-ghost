package com.termux.app.mobile.phonekey;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class ManagedPhoneKeyRepositoryTest {

    private static final String KEY_A = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u1 a";
    private static final String KEY_B = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAINUX7VqzN8nZ0xQ2kYH7cX0mQn7eQw2m5p6r8s9t0u2 b";

    @Test
    public void supportsAddEditSelectAndDelete() {
        ManagedPhoneKeyRepository repository = new ManagedPhoneKeyRepository(new MemoryStorage());
        repository.save(new ManagedPhoneKey("mac", "MacBook", KEY_A));
        repository.save(new ManagedPhoneKey("linux", "Linux", KEY_B));
        repository.select("mac");

        repository.save(new ManagedPhoneKey("mac", "MacBook Pro", KEY_A));

        Assert.assertEquals(2, repository.list().size());
        Assert.assertEquals("MacBook Pro", repository.selected().getName());
        repository.delete("mac");
        Assert.assertEquals(1, repository.list().size());
        Assert.assertEquals("linux", repository.selected().getId());
    }

    private static final class MemoryStorage implements ManagedPhoneKeyRepository.Storage {
        private final Map<String, String> values = new HashMap<>();
        @Override public String get(String key, String defaultValue) {
            String value = values.get(key);
            return value == null ? defaultValue : value;
        }
        @Override public void put(String key, String value) { values.put(key, value); }
    }
}
