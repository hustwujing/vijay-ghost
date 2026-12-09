package com.termux.app.mobile.shortcut;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ConnectionShortcutRepositoryTest {

    @Test
    public void savesMultipleShortcutsAndSelectedShortcut() {
        MemoryStorage storage = new MemoryStorage();
        ConnectionShortcutRepository repository = new ConnectionShortcutRepository(storage);
        ConnectionShortcut gpu = new ConnectionShortcut("gpu", "GPU 开发机",
            "ali-sh-updream-gpu-dev-01", "root");
        ConnectionShortcut dev = new ConnectionShortcut("dev", "开发机",
            "bd-bj-dtm-1", "wujing03");

        repository.save(gpu);
        repository.save(dev);
        repository.select("dev");

        List<ConnectionShortcut> shortcuts = repository.list();
        Assert.assertEquals(2, shortcuts.size());
        Assert.assertEquals(dev, repository.selected());
    }

    @Test
    public void updatingSameIdDoesNotCreateDuplicate() {
        ConnectionShortcutRepository repository = new ConnectionShortcutRepository(new MemoryStorage());
        repository.save(new ConnectionShortcut("gpu", "旧名称", "old.example", "root"));
        repository.save(new ConnectionShortcut("gpu", "新名称", "new.example", "deploy"));

        Assert.assertEquals(1, repository.list().size());
        Assert.assertEquals("new.example", repository.list().get(0).getHost());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsSshOptionInjectionInHost() {
        new ConnectionShortcut("bad", "Bad", "-oProxyCommand=evil", "root");
    }

    private static final class MemoryStorage implements ConnectionShortcutRepository.Storage {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public String get(String key, String defaultValue) {
            String value = values.get(key);
            return value == null ? defaultValue : value;
        }

        @Override
        public void put(String key, String value) {
            values.put(key, value);
        }
    }
}
