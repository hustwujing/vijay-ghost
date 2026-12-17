package com.termux.app.mobile.terminal;

import android.content.Context;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=28)
public class TerminalPreferencesTest {
    @Test public void defaultsMergeWithoutDuplicatesAndRespectDeletion() {
        Context context = RuntimeEnvironment.getApplication();
        TerminalPreferences prefs = new TerminalPreferences(context);
        assertArrayEquals(new String[]{"ls -a","codex --dangerously-bypass-approvals-and-sandbox","herdr"},
            prefs.get().commandList());
        assertEquals("Codex（跳过审批和沙箱）", prefs.get().names()[1]);
        context.getSharedPreferences("mobile_relay_terminal",0).edit().putString("commands","pwd\nls -a").apply();
        assertEquals(4, prefs.get().commandList().length);
        assertEquals("pwd", prefs.get().commandList()[0]);
        prefs.save(new TerminalSettingsData(14, TerminalSettingsData.DEFAULT_KEYS, "", false));
        assertEquals(0, prefs.get().commandList().length);
    }

    @Test public void aliasesSurviveBackupAndLegacyCommandsRemainUnchanged() throws Exception {
        TerminalPreferences prefs = new TerminalPreferences(RuntimeEnvironment.getApplication());
        String commands = "git status | head\npwd";
        prefs.save(new TerminalSettingsData(14, TerminalSettingsData.DEFAULT_KEYS, commands, false, "查看状态\n"));
        org.json.JSONObject backup = prefs.exportSettings();
        backup.remove("commandNames");
        prefs.importSettings(backup);
        assertArrayEquals(new String[]{"", ""}, prefs.get().names());
        backup.put("commandNames", "查看状态\n");
        prefs.importSettings(backup);
        assertArrayEquals(new String[]{"查看状态", ""}, prefs.get().names());
        assertEquals(commands, prefs.get().commands);
    }

    @Test public void onlyExplicitShortcutChangesReplaceNativeConfiguration() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        TerminalPreferences prefs = new TerminalPreferences(context);
        File file = new File(context.getFilesDir(), "home/.termux/termux.properties");
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        String nativeConfig = "# my config\nextra-keys=[['F1'], \\\n ['SHIFT']]\nextra-keys-style=all\n";
        Files.write(file.toPath(), nativeConfig.getBytes(StandardCharsets.UTF_8));
        prefs.save(new TerminalSettingsData(20, prefs.get().shortcutKeys, "pwd", true));
        assertEquals(nativeConfig, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        prefs.save(new TerminalSettingsData(20, "KEYBOARD,DRAWER", "pwd", true));
        assertEquals("[[\"KEYBOARD\",\"DRAWER\"]]", NativeTerminalKeys.readConfiguredKeys(file));
        assertTrue(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).contains("extra-keys-style=all"));
    }
}
