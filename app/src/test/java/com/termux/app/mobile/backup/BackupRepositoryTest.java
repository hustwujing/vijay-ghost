package com.termux.app.mobile.backup;

import android.content.Context;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.app.mobile.terminal.TerminalPreferences;
import com.termux.app.mobile.terminal.TerminalSettingsData;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class BackupRepositoryTest {
    @Test public void directAndRelayRoutesSurviveEncryptedBackup() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        ConnectionShortcutRepository cards = new ConnectionShortcutRepository(context);
        ConnectionShortcut direct = new ConnectionShortcut("lan", "LAN", ConnectionShortcut.Type.SSH,
            "172.16.0.2", "alice", true);
        ConnectionShortcut relay = new ConnectionShortcut("relay", "Relay", direct.getHost(), "alice");
        cards.save(direct);
        cards.save(relay);
        BackupRepository repository = new BackupRepository(context);
        char[] pass = "synthetic backup password".toCharArray();
        BackupPayload payload = repository.decrypt(repository.exportEncrypted(false, false, pass), pass);
        assertEquals(direct, payload.machines.get(0));
        assertEquals(relay, payload.machines.get(1));
    }

    @Test public void encryptedRestorePreservesUnrelatedMachinesAndRequiresLocalReadiness() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        OnboardingStateRepository states=new OnboardingStateRepository(context);
        states.save(new OnboardingState(OnboardingState.Step.COMPLETE,"alice",1234,true,true));
        ConnectionShortcutRepository cards=new ConnectionShortcutRepository(context);
        cards.save(new ConnectionShortcut("one","Original","one.example","alice"));
        TerminalPreferences terminal=new TerminalPreferences(context);
        terminal.save(new TerminalSettingsData(18,"ESC,TAB","pwd",true));
        BackupRepository repository=new BackupRepository(context);
        char[] pass="synthetic backup password".toCharArray();
        byte[] backup=repository.exportEncrypted(false,false,pass);
        cards.save(new ConnectionShortcut("one","Changed","changed.example","alice"));
        cards.save(new ConnectionShortcut("two","Keep","two.example","bob"));cards.select("two");
        terminal.save(new TerminalSettingsData(14,"ESC","",false));
        BackupPayload payload=repository.decrypt(backup,pass);
        assertFalse(payload.hasPassword());assertFalse(payload.hasTotp());
        repository.restore(payload,false);
        assertEquals(2,cards.list().size());assertEquals("Original",cards.list().get(0).getName());
        assertEquals("two",cards.selected().getId());assertEquals(18,terminal.get().fontSize);
        assertFalse(states.isComplete());assertFalse(states.load().isRuntimeProvisioned());
        assertEquals(OnboardingState.Step.TOTP,states.load().getStep());
    }
    @Test public void credentialsCannotBeWrittenWithoutExplicitConfirmation() throws Exception {
        Context context=RuntimeEnvironment.getApplication();BackupRepository repository=new BackupRepository(context);
        char[] pass="synthetic backup password".toCharArray();
        byte[] plain=BackupCipher.decrypt(repository.exportEncrypted(false,false,pass),pass);
        JSONObject json=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8));
        json.put("account","alice").put("password","synthetic-credential");
        BackupPayload payload=BackupPayload.parse(json);
        try{repository.restore(payload,false);fail("Unconfirmed credential written");}catch(IllegalArgumentException expected){}
        assertEquals("",new OnboardingStateRepository(context).load().getAccount());
        assertEquals(0,new ConnectionShortcutRepository(context).list().size());
    }
}
