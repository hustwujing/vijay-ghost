package com.termux.app.mobile.backup;

import android.content.Context;
import com.termux.app.mobile.OnboardingState;
import com.termux.app.mobile.OnboardingStateRepository;
import com.termux.app.mobile.credential.AndroidKeystoreRelayCredentialStore;
import com.termux.app.mobile.credential.RelayCredentialStore;
import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.shortcut.ConnectionShortcutRepository;
import com.termux.app.mobile.terminal.TerminalPreferences;
import com.termux.app.mobile.totp.AndroidKeystoreTotpSecretStore;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpExport;
import com.termux.app.mobile.totp.TotpSecretStore;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.List;

public final class BackupRepository {
    private final Context context;
    private final OnboardingStateRepository states;
    private final ConnectionShortcutRepository machines;
    private final TerminalPreferences terminal;
    private final RelayCredentialStore passwords;
    private final TotpSecretStore totps;
    public BackupRepository(Context context) {
        this.context=context.getApplicationContext();
        states=new OnboardingStateRepository(context); machines=new ConnectionShortcutRepository(context);
        terminal=new TerminalPreferences(context); passwords=new AndroidKeystoreRelayCredentialStore(context);
        totps=new AndroidKeystoreTotpSecretStore(context);
    }
    public byte[] exportEncrypted(boolean includePassword, boolean includeTotp, char[] passphrase) throws Exception {
        OnboardingState state=states.load(); JSONObject data=new JSONObject();
        data.put("version",1); data.put("account",state.getAccount()); data.put("relayPort",state.getRelayPort());
        JSONArray cards=new JSONArray();
        for(ConnectionShortcut card:machines.list()) {
            JSONObject value=new JSONObject(); value.put("id",card.getId()); value.put("name",card.getName());
            if (card.isDirect()) value.put("direct", true);
            value.put("type",card.getType().name()); value.put("host",card.getHost()); value.put("user",card.getUser()); value.put("preferences",PortablePreferences.capture(context,card)); cards.put(value);
        }
        data.put("machines",cards); data.put("terminal",terminal.exportSettings());
        if(includePassword && !state.getAccount().isEmpty()) {
            char[] password=passwords.get(state.getAccount());
            if(password!=null) try{data.put("password",new String(password));}finally{Arrays.fill(password,'\0');}
        }
        if(includeTotp && !state.getAccount().isEmpty()) {
            TotpConfiguration configuration=totps.get(state.getAccount());
            if(configuration!=null) data.put("totp",TotpExport.uri(state.getAccount(),configuration));
        }
        BackupPayload.parse(data);
        byte[] plain=data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try{return BackupCipher.encrypt(plain,passphrase);}finally{Arrays.fill(plain,(byte)0);}
    }
    public BackupPayload decrypt(byte[] encrypted,char[] passphrase) throws Exception {
        byte[] plain=BackupCipher.decrypt(encrypted,passphrase);
        try{return BackupPayload.decode(plain);}
        finally{Arrays.fill(plain,(byte)0);}
    }
    public void restore(BackupPayload payload,boolean credentialsConfirmed) throws Exception {
        synchronized(com.termux.app.mobile.runtime.RelayConnectionLock.INSTANCE) {
        if((payload.hasPassword() || payload.hasTotp()) && !credentialsConfirmed) throw new IllegalArgumentException("Credential confirmation required");
        // Resolve merge and terminal validation before the first write.
        List<ConnectionShortcut> merged=payload.merge(machines.list());
        TerminalPreferences.validate(payload.terminal);
        boolean hasTotp=payload.hasTotp() || (!payload.account.isEmpty() && totps.get(payload.account)!=null);
        if(!payload.account.isEmpty()&&!payload.account.equals(states.load().getAccount())) {
            new com.termux.app.mobile.runtime.RuntimeProvisioner(context).stop();
            new com.termux.app.mobile.runtime.RelayAuthenticator().disconnect();
        }
        if(payload.hasTotp()) totps.put(payload.account,payload.totp);
        for(ConnectionShortcut card:merged) machines.save(card);
        terminal.importSettings(payload.terminal);
        for(ConnectionShortcut card:payload.machines)if(payload.preferences.containsKey(card.getId()))
            PortablePreferences.restore(context,card,payload.preferences.get(card.getId()));
        if(!payload.account.isEmpty()) {
            // Runtime status and SSH identity belong to this installation, never the backup.
            states.save(new OnboardingState(hasTotp?OnboardingState.Step.RUNTIME:OnboardingState.Step.TOTP,
                payload.account,payload.relayPort,hasTotp,false));
        }
        new com.termux.app.mobile.runtime.ChannelControls(context).setAuthBlocked(false);
        char[] candidate = payload.hasPassword() && hasTotp ? payload.password.toCharArray() : null;
        try { com.termux.app.mobile.runtime.PendingRelayPassword.stage(payload.account, candidate); }
        finally { if (candidate != null) Arrays.fill(candidate,'\0'); }
        }
    }
}
