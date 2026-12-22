package com.termux.app.mobile.shortcut;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ConnectionShortcutRepositoryTest {

    @Test public void directRouteIsExplicitAndSurvivesReload() {
        MemoryStorage storage = new MemoryStorage();
        ConnectionShortcutRepository repo = new ConnectionShortcutRepository(storage);
        ConnectionShortcut normal = new ConnectionShortcut("relay", "Mac", "10.1.2.3", "alice");
        ConnectionShortcut direct = new ConnectionShortcut("lan", "Mac", ConnectionShortcut.Type.SSH,
            normal.getHost(), normal.getUser(), true);
        repo.save(normal);
        repo.save(direct);
        List<ConnectionShortcut> cards = new ConnectionShortcutRepository(storage).list();
        Assert.assertFalse(cards.get(0).isDirect());
        Assert.assertTrue(cards.get(1).isDirect());
        Assert.assertNotEquals(cards.get(0).endpoint(), cards.get(1).endpoint());
    }

    @Test public void sharedAndLinkLocalAddressesSurviveReload() {
        MemoryStorage storage = new MemoryStorage();
        ConnectionShortcutRepository repo = new ConnectionShortcutRepository(storage);
        for (String ip : new String[]{"100.100.50.7", "100.64.0.1", "100.127.255.254",
                "169.254.1.1", "10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.0.1"}) {
            ConnectionShortcut card = new ConnectionShortcut("lan", "Mac", ConnectionShortcut.Type.SSH, ip, "alice", true);
            repo.save(card);
            Assert.assertEquals(card, new ConnectionShortcutRepository(storage).selected());
        }
    }

    @Test public void unusualLanMustMatchTheActualInterfacePrefix() {
        byte[] local = {(byte) 198, 18, 4, 7};
        Assert.assertTrue(ConnectionShortcut.sameSubnet(0xc6120501, local, 23));
        Assert.assertFalse(ConnectionShortcut.sameSubnet(0xc6120501, local, 24));
        Assert.assertFalse(ConnectionShortcut.sameSubnet(0xc6120501, local, 0));
        Assert.assertFalse(ConnectionShortcut.sameSubnet(0xc6120501, new byte[16], 24));
        ConnectionShortcut offline = ConnectionShortcut.fromStorage("id", "Lab",
            ConnectionShortcut.Type.SSH, "198.18.4.9", "alice", true);
        Assert.assertTrue(offline.isDirect());
        Assert.assertFalse(offline.directAddressAvailable());
    }

    @Test public void invalidLanRoutesCannotBecomeDirectTargets() {
        for (String host : new String[]{"100.63.255.255","100.128.0.0","169.255.1.1","127.0.0.1","172.32.0.1","10.0.0.256","10.01.0.1","example.org","192.168.1"}) {
            Assert.assertThrows(IllegalArgumentException.class, () ->
                new ConnectionShortcut("m", "Mac", ConnectionShortcut.Type.SSH, host, "alice", true));
        }
        Assert.assertThrows(IllegalArgumentException.class, () ->
            new ConnectionShortcut("b", "B", ConnectionShortcut.Type.BASTION, "10.1.2.3", "", true));
    }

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

    @Test
    public void storesBastionWithoutTargetAccount() {
        ConnectionShortcutRepository repository = new ConnectionShortcutRepository(new MemoryStorage());
        ConnectionShortcut bastion = new ConnectionShortcut("gpu", "GPU 堡垒机",
            ConnectionShortcut.Type.BASTION, "ali-sh-updream-gpu-dev-01", "");

        repository.save(bastion);

        ConnectionShortcut restored = repository.list().get(0);
        Assert.assertEquals(ConnectionShortcut.Type.BASTION, restored.getType());
        Assert.assertEquals("ali-sh-updream-gpu-dev-01", restored.getHost());
        Assert.assertEquals("", restored.getUser());
    }

    @Test
    public void legacyShortcutDefaultsToSsh() {
        MemoryStorage storage = new MemoryStorage();
        storage.put("items", "[{\"id\":\"dev\",\"name\":\"开发机\"," +
            "\"host\":\"dev.internal\",\"user\":\"deploy\"}]");

        ConnectionShortcut restored = new ConnectionShortcutRepository(storage).list().get(0);

        Assert.assertEquals(ConnectionShortcut.Type.SSH, restored.getType());
        Assert.assertEquals("deploy", restored.getUser());
    }

    @Test(expected = IllegalArgumentException.class)
    public void bastionRejectsMenuCommandInjection() {
        new ConnectionShortcut("bad", "Bad", ConnectionShortcut.Type.BASTION,
            "ali-sh; id", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void sshShortcutRequiresTargetAccount() {
        new ConnectionShortcut("bad", "Bad", ConnectionShortcut.Type.SSH,
            "dev.internal", "");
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
