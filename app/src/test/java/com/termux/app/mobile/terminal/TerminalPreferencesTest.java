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
