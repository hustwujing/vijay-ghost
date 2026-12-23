package com.termux.app.mobile.desktop;
import org.junit.Test;
import static org.junit.Assert.*;

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=28, application=android.app.Application.class)
public class DesktopClipboardTest {
    @Test public void boundedPlainText() {
        String full = new String(new char[65536]).replace('\0','a');
        assertTrue(DesktopClipboard.safe(full));
        assertFalse(DesktopClipboard.safe(full+"a"));
        assertTrue(DesktopClipboard.safe("代码\nhello"));
        assertFalse(DesktopClipboard.safe("验证码 123456"));
        assertFalse(DesktopClipboard.safe("sk-abcdefg123456789"));
    }

    static class Memory implements DesktopClipboard.Board {
        String text = "before";
        boolean active = true;
        int writes;
        public boolean active() { return active; }
        public String read() { return text; }
        public void write(String value) { text = value; writes++; }
    }

    Memory memory = new Memory();
    java.util.List<String> sent = new java.util.ArrayList<>();
    int conflicts;
    DesktopClipboard sync = new DesktopClipboard(memory, sent::add, () -> conflicts++);

    @Test public void changesOnlyAndNoEcho() {
        sync.poll(0);
        assertEquals("1:-1:0:1:",sent.get(0));
        sync.receive("1:1:44:",1);
        sync.poll(2);
        sync.receive("1:2:45:5L2g5aW9",3);
        assertEquals("你好",memory.text);
        sync.poll(4);
        assertEquals("3:45:0:1:",sent.get(2));
        sync.receive("1:2:46:YQ==",5);
        assertEquals(1,memory.writes);
        sync.receive("1:3:45:",6);
        memory.text = "a";
        sync.poll(7);
        assertEquals("4:45:0:1:YQ==",sent.get(3));
        sync.receive("1:4:46:Yg==",8);
        assertEquals("a",memory.text);
        assertEquals(1,conflicts);
        sync.resolve(1,9);
        assertEquals("a",memory.text);
        sync.receive("1:5:46:",10);
        assertEquals("b",memory.text);
    }

    @Test public void lockPauseHandoffAndTimeoutDiscard() {
        sync.poll(0);
        sync.receive("1:1:2:",1);
        sync.poll(2);
        memory.active = false;
        sync.receive("1:2:3:YQ==",3);
        memory.active = true;
        memory.text = "changed while locked";
        sync.poll(4);
        assertEquals("3:-2:0:1:",sent.get(2));
        assertEquals("4:-1:0:1:",sent.get(3));
        sync.stop();
        sync.receive("1:4:4:YQ==",5);
        sync.poll(6);
        sync.receive("1:6:4:",7);
        sync.poll(8);
        sync.receive("1:7:5:YQ==",3010);
        assertEquals(0,memory.writes);
    }

    @Test public void foregroundReturnComparesBothSidesWithoutUploadingOldText() {
        class Versioned extends Memory {
            long version = 10;
            public long version() { return version; }
            public boolean changed() { return false; }
        }
        Versioned board = new Versioned();
        java.util.List<Boolean> notices = new java.util.ArrayList<>();
        DesktopClipboard bridge = new DesktopClipboard(board, sent::add, () -> conflicts++, notices::add);
        bridge.poll(0);
        bridge.receive("1:1:4:",1);
        bridge.suspend();
        board.active = false;
        board.version++;
        board.text = "a";
        assertEquals(1,sent.size());
        board.active = true;
        bridge.poll(4);
        assertEquals("2:4:0:1:YQ==",sent.get(1));
        assertTrue(notices.isEmpty());
        bridge.receive("1:2:5:",5);
        assertEquals(java.util.Collections.singletonList(true),notices);
        bridge.suspend();
        bridge.poll(6);
        assertEquals("3:5:0:1:",sent.get(2));
        bridge.receive("1:3:6:Yg==",7);
        assertEquals("b",board.text);
        bridge.poll(8);
        bridge.suspend();
        board.version++;
        board.text = "c";
        bridge.receive("1:4:7:ZA==",9);
        assertEquals("c",board.text);
        bridge.poll(10);
        bridge.receive("1:5:7:ZA==",11);
        assertEquals(1,conflicts);
        assertEquals("c",board.text);
        assertEquals(java.util.Arrays.asList(true,false),notices);
    }

    @Test public void hardStopDiscardsSuspendedBaseline() {
        sync.poll(0);
        sync.receive("1:1:3:",1);
        sync.suspend();
        sync.stop();
        memory.text="copied while locked";
        sync.poll(2);
        assertTrue(sent.get(sent.size()-1).endsWith(":-1:0:1:"));
    }

    @Test public void plainTextOnly() {
        android.content.ClipData data = android.content.ClipData.newPlainText("note", "hello");
        assertEquals("hello", DesktopClipboard.plain(data));
        android.os.PersistableBundle flags = new android.os.PersistableBundle();
        flags.putBoolean("android.content.extra.IS_SENSITIVE", true);
        data.getDescription().setExtras(flags);
        assertNull(DesktopClipboard.plain(data));
        assertNull(DesktopClipboard.plain(android.content.ClipData.newHtmlText("note","hello","<b>hello</b>")));
        assertNull(DesktopClipboard.plain(android.content.ClipData.newRawUri("note",android.net.Uri.parse("content://file"))));
    }

    @Test public void boundedChunksAndSkip() {
        sync.poll(0);
        sync.receive("1:1:2:",1);
        memory.text = new String(new char[65536]).replace('\0','a');
        sync.poll(2);
        assertEquals(31,sent.size());
        for (String part: sent) assertTrue(part.length()<4096);
        sync.receive("1:2:3:Yg==",3);
        assertEquals(1,conflicts);
        sync.resolve(0,4);
        sync.poll(4);
        assertEquals("3:3:0:1:",sent.get(31));
        assertEquals(0,memory.writes);
    }

    @Test public void oldMacNeverGetsLocalContent() {
        sync.poll(0);
        memory.text = "copied before handshake";
        assertFalse(sync.baselineTimedOut(2999));
        assertTrue(sync.baselineTimedOut(3000));
        sync.stop();
        assertEquals(java.util.Arrays.asList("1:-1:0:1:", "2:-2:0:1:"),sent);
    }

    private void conflict() {
        sync.poll(0);
        sync.receive("1:1:4:",1);
        memory.text = "local";
        sync.poll(2);
        sync.receive("1:2:5:YQ==",3);
        assertTrue(sync.hasConflict());
    }

    @Test public void changedDuringConflict() {
        conflict();
        memory.text = "newer";
        sync.resolve(1,4);
        assertFalse(sync.hasConflict());
        sync.receive("1:3:5:",5);
        assertEquals("newer",memory.text);
    }

    @Test public void changedDuringValidation() {
        conflict();
        sync.resolve(1,4);
        memory.text = "newer";
        sync.receive("1:3:5:",5);
        assertEquals("newer",memory.text);
    }

    @Test public void macChangedBeforeResolution() {
        conflict();
        sync.resolve(1,4);
        sync.receive("1:3:6:Yg==",5);
        assertEquals("local",memory.text);
        assertFalse(sync.hasConflict());
    }

    @Test public void lockGapCancelsConflict() {
        conflict();
        sync.resolve(1,4);
        sync.receive("1:0:0:-",5);
        assertFalse(sync.hasConflict());
        sync.receive("1:3:5:",6);
        sync.poll(7);
        assertTrue(sent.get(sent.size()-1).endsWith(":-1:0:1:"));
        assertEquals("local",memory.text);
    }

    @Test public void expiredValidation() {
        conflict();
        sync.resolve(1,4);
        sync.receive("1:3:5:",3005);
        sync.poll(3006);
        assertFalse(sync.hasConflict());
        assertEquals("local",memory.text);
    }

    @Test public void excludedPhoneCannotBeOfferedForUpload() {
        sync.poll(0);
        sync.receive("1:1:4:",1);
        memory.text = null;
        sync.poll(2);
        sync.receive("1:2:5:Yg==",3);
        assertTrue(sync.hasConflict());
        assertFalse(sync.canUsePhone());
        sync.resolve(0,4);
        assertEquals(0,memory.writes);
    }

    @Test public void validPhoneUploadRequiresAcknowledgment() {
        java.util.List<Boolean> notices = new java.util.ArrayList<>();
        sync = new DesktopClipboard(memory, sent::add, () -> conflicts++, notices::add);
        conflict();
        assertTrue(sync.canUsePhone());
        sync.resolve(2,4);
        assertEquals("3:5:0:1:bG9jYWw=",sent.get(2));
        assertTrue(notices.isEmpty());
        sync.receive("1:3:6:",5);
        assertEquals(java.util.Collections.singletonList(true),notices);
        assertFalse(sync.canUsePhone());
    }

    @Test public void macChangedBeforePhoneUpload() {
        conflict();
        sync.resolve(2,4);
        assertTrue(sent.get(2).startsWith("3:5:0:1:"));
        sync.receive("1:3:6:Yg==",5);
        assertEquals("local",memory.text);
        assertFalse(sync.hasConflict());
    }

    @Test public void lockWithoutValidation() {
        conflict();
        sync.receive("1:0:0:-",4);
        assertFalse(sync.hasConflict());
        sync.resolve(1,5);
        assertEquals("local",memory.text);
    }

    @Test public void expiredConflict() {
        conflict();
        sync.poll(31000);
        assertFalse(sync.hasConflict());
        assertEquals("local",memory.text);
    }

    @Test public void codeAndLinks() {
        assertFalse(DesktopClipboard.safe("mailto:person@example.org"));
        assertFalse(DesktopClipboard.safe("https://example.org"));
        assertTrue(DesktopClipboard.safe("port = 8080\n// 2026\nhttps://example.org"));
        assertFalse(DesktopClipboard.safe("https://example.org?token=secret"));
        assertFalse(DesktopClipboard.safe("342551"));
    }
}
