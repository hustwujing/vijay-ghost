package com.termux.app.mobile.terminal;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class NativeTerminalKeysTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void defaultIsOneNativeRowAndCustomKeysWrapAtNine() {
        assertEquals("[[\"ESC\",\"CTRL\",\"ALT\",\"LEFT\",\"DOWN\",\"UP\",\"RIGHT\",\"KEYBOARD\",\"TAB\"]]", NativeTerminalKeys.DEFAULT_CONFIG);
        assertEquals("[[\"ESC\",\"CTRL\",\"ALT\",\"LEFT\",\"DOWN\",\"UP\",\"RIGHT\",\"KEYBOARD\",\"TAB\"],[\"DRAWER\",\"HOME\"]]",
            NativeTerminalKeys.toConfig(TerminalSettingsData.DEFAULT_KEYS + ",DRAWER,HOME"));
    }

    @Test public void readsNativeMultilineAndDoesNotCreateMissingConfig() throws Exception {
        File file = new File(temporary.getRoot(), "termux.properties");
        assertNull(NativeTerminalKeys.readConfiguredKeys(file));
        assertFalse(file.exists());
        String original = "# custom layout\nextra-keys = [[{key: 'ESC', popup: 'DRAWER'}], \\\n ['F1', 'SHIFT']]\nextra-keys-style = arrows-only\n";
        Files.write(file.toPath(), original.getBytes(StandardCharsets.UTF_8));
        assertEquals("[[{key: 'ESC', popup: 'DRAWER'}], ['F1', 'SHIFT']]", NativeTerminalKeys.readConfiguredKeys(file));
        assertEquals(original, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void replacesOnlyExtraKeysIncludingMultilineAndDuplicateDefinitions() throws Exception {
        String original = "# keep this comment\r\nextra-keys = [['ESC'], \\\r\n ['TAB']]\r\nextra-keys-style = arrows-only\r\n# extra-keys = example\r\nother = one\\\r\n two\r\nextra-keys: [['F1']]\r\n";
        String updated = NativeTerminalKeys.updateExtraKeys(original, "[[\"KEYBOARD\"]]");
        assertEquals("# keep this comment\r\nextra-keys = [[\"KEYBOARD\"]]\r\nextra-keys-style = arrows-only\r\n# extra-keys = example\r\nother = one\\\r\n two\r\n", updated);
    }

    @Test public void writesAtomicReplacementPreservingOtherSettings() throws Exception {
        File file = temporary.newFile("termux.properties");
        Files.write(file.toPath(), "# personal\nextra-keys-style=all".getBytes(StandardCharsets.UTF_8));
        NativeTerminalKeys.write(file, "KEYBOARD,DRAWER");
        assertEquals("[[\"KEYBOARD\",\"DRAWER\"]]", NativeTerminalKeys.readConfiguredKeys(file));
        assertTrue(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).startsWith("# personal\nextra-keys-style=all\n"));
        assertEquals(1, temporary.getRoot().list().length);
    }
}
