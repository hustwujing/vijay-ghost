package com.termux.app.mobile.backup;

import com.termux.app.mobile.shortcut.ConnectionShortcut;
import com.termux.app.mobile.terminal.TerminalPreferences;
import com.termux.app.mobile.totp.TotpConfiguration;
import com.termux.app.mobile.totp.TotpParser;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A fully validated snapshot. No storage mutations occur while parsing. */
public final class BackupPayload {
    final String account;
    final int relayPort;
    final List<ConnectionShortcut> machines;
    final JSONObject terminal;
    final Map<String,JSONObject> preferences=new LinkedHashMap<>();
    final String password;
    final TotpConfiguration totp;
    private BackupPayload(String account, int port, List<ConnectionShortcut> machines,
                          JSONObject terminal, String password, TotpConfiguration totp) {
        this.account=account; this.relayPort=port; this.machines=Collections.unmodifiableList(machines);
        this.terminal=terminal; this.password=password; this.totp=totp;
    }
    public static BackupPayload decode(byte[] bytes) throws JSONException {
        if(bytes.length>BackupCipher.MAX_FILE_BYTES)throw new IllegalArgumentException("Payload too large");
        String json;
        try {
            json=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }catch(java.nio.charset.CharacterCodingException invalid){throw new IllegalArgumentException("Invalid encoding");}
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<json.length();i++) {
            char c=json.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;}
            else if(c=='"')quoted=true;
            else if(c=='\'' || c=='/')throw new IllegalArgumentException("Nonstandard JSON");
            else if(c=='{' || c=='['){if(++depth>16)throw new IllegalArgumentException("Excessive nesting");}
            else if(c=='}' || c==']'){if(--depth<0)throw new IllegalArgumentException("Invalid JSON");}
        }
        if(depth!=0 || quoted)throw new IllegalArgumentException("Invalid JSON");
        return parse(new JSONObject(json));
    }
    public static BackupPayload parse(JSONObject object) throws JSONException {
        if (!(object.get("version") instanceof Integer) || object.getInt("version") != 1)
            throw new IllegalArgumentException("Unsupported backup version");
        String account = string(object,"account",64);
        if (!account.isEmpty() && !account.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("Invalid account");
        Object portValue=object.get("relayPort");
        if (!(portValue instanceof Integer)) throw new IllegalArgumentException("Invalid port");
        int port=(Integer)portValue;
        if (port<0 || port>65535) throw new IllegalArgumentException("Invalid port");
        JSONArray array=object.getJSONArray("machines");
        if(array.length()>200) throw new IllegalArgumentException("Too many machines");
        Map<String,ConnectionShortcut> machines=new LinkedHashMap<>();
        for(int i=0;i<array.length();i++) {
            JSONObject m=array.getJSONObject(i);
            if (m.has("direct") && !(m.get("direct") instanceof Boolean))
                throw new IllegalArgumentException("Invalid SSH route");
            ConnectionShortcut card=ConnectionShortcut.fromStorage(string(m,"id",64),string(m,"name",64),
                ConnectionShortcut.Type.valueOf(string(m,"type",16)),string(m,"host",253),string(m,"user",64),m.has("direct") && m.getBoolean("direct"));
            if(machines.put(card.getId(),card)!=null) throw new IllegalArgumentException("Duplicate machine");
        }
        JSONObject terminal=new JSONObject(object.getJSONObject("terminal").toString());
        TerminalPreferences.validate(terminal);
        String password=object.has("password")?string(object,"password",4096):null;
        if(password!=null && (password.isEmpty() || account.isEmpty() || password.indexOf('\0')>=0 ||
            password.indexOf('\r')>=0 || password.indexOf('\n')>=0))
            throw new IllegalArgumentException("Invalid credential");
        TotpConfiguration totp=null;
        if(object.has("totp")) {
            String uri=string(object,"totp",16384);
            if(account.isEmpty() || !uri.startsWith("otpauth://totp/")) throw new IllegalArgumentException("Invalid TOTP");
            totp=TotpParser.parse(uri);
        }
        BackupPayload payload=new BackupPayload(account,port,new ArrayList<>(machines.values()),terminal,password,totp);
        for(int i=0;i<array.length();i++){
            JSONObject item=array.getJSONObject(i);
            if(!item.has("preferences"))continue;
            JSONObject prefs=new JSONObject(item.getJSONObject("preferences").toString());
            String id=item.getString("id");
            PortablePreferences.validate(prefs,machines.get(id));
            payload.preferences.put(id,prefs);
        }
        return payload;
    }
    private static String string(JSONObject object,String key,int max) throws JSONException {
        Object value=object.get(key);
        if(!(value instanceof String) || ((String)value).length()>max) throw new IllegalArgumentException("Invalid backup field");
        return (String)value;
    }
    public boolean hasPassword(){return password!=null;}
    public boolean hasTotp(){return totp!=null;}
    public int machineCount(){return machines.size();}
    public List<ConnectionShortcut> merge(List<ConnectionShortcut> existing) {
        Map<String,ConnectionShortcut> merged=new LinkedHashMap<>();
        for(ConnectionShortcut card:existing) merged.put(card.getId(),card);
        for(ConnectionShortcut card:machines) merged.put(card.getId(),card);
        if(merged.size()>200) throw new IllegalArgumentException("Merged machine limit exceeded");
        return new ArrayList<>(merged.values());
    }
}
