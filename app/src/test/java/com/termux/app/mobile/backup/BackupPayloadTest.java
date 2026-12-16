package com.termux.app.mobile.backup;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;
import com.termux.app.mobile.shortcut.ConnectionShortcut;

public class BackupPayloadTest {
    private JSONObject fixture() throws Exception {
        return new JSONObject("{\"version\":1,\"account\":\"alice\",\"relayPort\":0,\"machines\":[{\"id\":\"one\",\"name\":\"Server\",\"type\":\"SSH\",\"host\":\"host.example\",\"user\":\"alice\"}],\"terminal\":{\"fontSize\":14,\"shortcutKeys\":\"ESC,TAB\",\"commands\":\"\",\"remoteTmux\":false}}");
    }
    @Test public void roundTripsAndMergesWithoutRemovingUnrelatedCards() throws Exception {
        BackupPayload payload = BackupPayload.parse(fixture());
        ConnectionShortcut old = new ConnectionShortcut("one", "Old", "old.example", "alice");
        ConnectionShortcut unrelated = new ConnectionShortcut("two", "Keep", "keep.example", "bob");
        java.util.List<ConnectionShortcut> merged = payload.merge(Arrays.asList(old, unrelated));
        assertEquals(2, merged.size()); assertEquals("Server", merged.get(0).getName());
        assertEquals(unrelated, merged.get(1));
        assertFalse(payload.hasPassword()); assertFalse(payload.hasTotp());
    }
    @Test public void rejectsDuplicateCardsMalformedSecretsAndUnknownSchemaBeforeRestore() throws Exception {
        JSONObject bad = fixture(); bad.getJSONArray("machines").put(bad.getJSONArray("machines").get(0)); rejected(bad);
        bad = fixture(); bad.put("totp", "garbage"); rejected(bad);
        bad = fixture(); bad.put("version", 2); rejected(bad);
        bad = fixture(); bad.put("relayPort", -1); rejected(bad);
        bad = fixture(); bad.put("password", ""); rejected(bad);
        bad = fixture(); bad.getJSONObject("terminal").put("fontSize", 1000); rejected(bad);
        bad = fixture(); bad.getJSONArray("machines").getJSONObject(0).put("host", "x;touch /tmp/evil"); rejected(bad);
    }
    @Test public void rejectsExcessiveNestingAndInvalidUtf8() throws Exception {
        StringBuilder deep=new StringBuilder();for(int i=0;i<1000;i++)deep.append('[');
        try{BackupPayload.decode(deep.toString().getBytes("UTF-8"));fail("Deep input accepted");}
        catch(IllegalArgumentException expected){}
        try{BackupPayload.decode(new byte[]{(byte)0xc3,0x28});fail("Invalid UTF-8 accepted");}
        catch(IllegalArgumentException expected){}
        assertEquals(1,BackupPayload.decode(fixture().toString().getBytes("UTF-8")).machineCount());
    }
    @Test public void rejectsAccountsAndPasswordsNotAcceptedByCredentialStoreAndAuthenticator() throws Exception {
        JSONObject bad=fixture();bad.put("account","alice@example.com");rejected(bad);
        char[] longAccount=new char[65];java.util.Arrays.fill(longAccount,'a');
        bad=fixture();bad.put("account",new String(longAccount));rejected(bad);
        for(String password:new String[]{"synthetic\ncredential","synthetic\rcredential","synthetic\0credential"}) {
            bad=fixture();bad.put("password",password);rejected(bad);
        }
        JSONObject valid=fixture().put("account","Alice_01.test-name").put("password","synthetic-credential");
        assertTrue(BackupPayload.parse(valid).hasPassword());
    }
    private void rejected(JSONObject bad) throws Exception {
        try { BackupPayload.parse(bad); fail("Invalid payload accepted"); }
        catch (IllegalArgumentException | org.json.JSONException expected) { }
    }
}
